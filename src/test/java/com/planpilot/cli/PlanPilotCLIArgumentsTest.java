package com.planpilot.cli;

import com.planpilot.ai.LLMClient;
import com.planpilot.ai.LLMClientException;
import com.planpilot.ai.PlanningAgent;
import com.planpilot.config.PlanPilotApplicationFactory;
import com.planpilot.controller.PlanPilotController;
import com.planpilot.domain.*;
import com.planpilot.event.PlanningEventPublisher;
import com.planpilot.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Scanner;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PlanPilotCLIArgumentsTest {
    @TempDir Path directory;
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-22T09:00:00Z"), ZoneOffset.UTC);
    private static final String GENERAL = """
            {"title":"Réviser notes", "deadline":"2026-12-10T17:00",
             "estimatedHours":2,"taskKind":"GENERAL"}
            """;
    private static final String ACADEMIC = """
            {"title":"Design report", "deadline":"2026-12-10T17:00",
             "estimatedHours":2,"taskKind":"ACADEMIC","courseCode":"eecs3311",
             "assessmentWeight":20,"academicTaskType":"ASSIGNMENT"}
            """;

    private PlanPilotController controller(LLMClient client) {
        var publisher = new PlanningEventPublisher();
        var courses = new CourseService();
        var tasks = new TaskService(courses, publisher);
        var availability = new AvailabilityService();
        var progress = new ProgressService(publisher, clock, directory.resolve("workspace.json"));
        var schedules = new ScheduleService(tasks, availability,
                new SchedulePlanner(task -> 1, new ConflictDetector(), clock),
                new UserPreferences(60, StudyPeriod.ANY, 10), publisher);
        progress.setWorkspaceSnapshotSupplier(() -> schedules.snapshot(courses.getCourses()));
        var agent = client == null ? null : new PlanningAgent(client);
        return new PlanPilotController(courses, tasks, availability, schedules, progress,
                agent == null ? null : new EffortEstimator(agent), agent);
    }

    private Path file(String text) throws Exception {
        return Files.writeString(directory.resolve("task description.txt"), text, StandardCharsets.UTF_8);
    }

    private Result launch(String[] args, String input, Supplier<PlanPilotController> controllers) {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int code = PlanPilotCLI.launch(args, new Scanner(input),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), controllers);
        return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @Test void helpDoesNotConstructServicesOrReadConfiguration() {
        var result = launch(new String[]{"--help"}, "", () -> { throw new AssertionError("Opened workspace"); });
        assertEquals(0, result.code());
        assertTrue(result.output().contains("Usage: java -jar PlanPilot.jar"));
        assertTrue(result.errors().isEmpty());
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> badArguments() {
        return Stream.of(new String[]{"-input"}, new String[]{"-LLMAPI"}, new String[]{"--unknown"},
                new String[]{"task.txt"}, new String[]{"--help", "-input", "task.txt"},
                new String[]{"-input", "-LLMAPI"}, new String[]{"-input", "a", "-input", "b"},
                new String[]{"-LLMAPI", "-LLMAPI", "-input", "a"}, new String[]{"-input", "\0"})
                .map(args -> org.junit.jupiter.params.provider.Arguments.of((Object) args));
    }

    @ParameterizedTest @MethodSource("badArguments")
    void rejectsInvalidArgumentsBeforeOpeningWorkspace(String[] args) {
        var result = launch(args, "", () -> { throw new AssertionError("Opened workspace"); });
        assertEquals(2, result.code());
        assertTrue(result.errors().contains("Usage:"));
    }

    @Test void noArgumentsStillRunTheOriginalInteractiveMenu() {
        var controller = controller(null);
        var result = launch(new String[0], "2\nEECS3311\nSoftware Design\n1\n0\n", () -> controller);
        assertEquals(0, result.code());
        assertTrue(result.output().contains("17. View/change scheduling preferences"));
        assertTrue(result.output().contains("Course added."));
        assertTrue(result.output().contains("Goodbye."));
        assertEquals(1, controller.getCourses().size());
    }

    @Test void missingEmptyDirectoryAndNonUtf8InputsFailBeforeAiOrPersistence() throws Exception {
        Path empty = file(" \n\t");
        Path invalid = Files.write(directory.resolve("invalid.txt"), new byte[]{(byte) 0xC3, 0x28});
        for (Path path : new Path[]{directory.resolve("absent.txt"), empty, directory, invalid}) {
            var result = launch(new String[]{"-input", path.toString()}, "",
                    () -> { throw new AssertionError("Opened workspace for invalid input"); });
            assertEquals(2, result.code());
            assertTrue(result.errors().contains("Error:"));
        }
    }

    @Test void utf8InstructionsReachExistingParserAndAcceptedTaskRestoresThroughApplicationFactory() throws Exception {
        String instructions = "Préparer le rapport pour EECS3311";
        var controller = controller((system, prompt) -> {
            assertTrue(prompt.contains(instructions));
            return ACADEMIC;
        });
        controller.addCourse(new Course("EECS3311", "Software Design"));
        var result = launch(new String[]{"-LLMAPI", "-input", file(instructions).toString()}, "accept\n", () -> controller);
        assertEquals(0, result.code(), result.errors());
        assertTrue(result.output().contains("AI task proposal (not yet saved)"));
        assertEquals(1, controller.getCourses().size());
        assertEquals(1, controller.getTasks().size());
        var task = assertInstanceOf(AcademicTask.class, controller.getTasks().get(0));
        assertSame(controller.getCourses().get(0), task.getCourse());
        var restored = PlanPilotApplicationFactory.create(directory.resolve("workspace.json"), clock).controller();
        assertEquals(task.getId(), restored.getTasks().get(0).getId());
        assertEquals("EECS3311", restored.getCourses().get(0).getCode());
    }

    @Test void fileModeNeedsExplicitConfirmationAndCanBeCancelled() throws Exception {
        Path input = file("Read my notes");
        for (String answer : new String[]{"cancel\n", "/cancel\n", ""}) {
            var controller = controller((system, prompt) -> GENERAL);
            var result = launch(new String[]{"-input", input.toString()}, answer, () -> controller);
            assertEquals(answer.isEmpty() ? 1 : 0, result.code());
            assertTrue(controller.getTasks().isEmpty());
            assertFalse(Files.exists(directory.resolve("workspace.json")));
        }
    }

    @Test void inputFlagAlsoWorksWithoutExplicitLlmFlagAndWithItAfterFilename() throws Exception {
        Path input = file("Read notes");
        for (String[] args : new String[][]{{"-input", input.toString()}, {"-input", input.toString(), "-LLMAPI"}}) {
            var controller = controller((system, prompt) -> GENERAL);
            var result = launch(args, "accept\n", () -> controller);
            assertEquals(0, result.code(), result.errors());
            assertEquals("Réviser notes", controller.getTasks().get(0).getTitle());
        }
    }

    @Test void proposalCanBeEditedBeforeItIsSaved() throws Exception {
        var controller = controller((system, prompt) -> GENERAL);
        String answers = "edit\nEdited title\n\n3\n\n\n\naccept\n";
        var result = launch(new String[]{"-input", file("Read notes").toString()}, answers, () -> controller);
        assertEquals(0, result.code(), result.errors());
        assertEquals("Edited title", controller.getTasks().get(0).getTitle());
        assertEquals(3, controller.getTasks().get(0).getEstimatedHours());
    }

    @Test void missingCourseIsNeverInventedAndExistingCourseCanBeExplicitlySelected() throws Exception {
        Path input = file("Prepare a report");
        var controller = controller((system, prompt) -> ACADEMIC);
        var result = launch(new String[]{"-input", input.toString()}, "accept\n", () -> controller);
        assertEquals(1, result.code());
        assertTrue(result.errors().contains("No courses exist in this workspace"));
        assertTrue(result.errors().contains("menu option 2"));
        assertTrue(result.errors().contains("same -Dplanpilot.progress.file setting"));
        assertTrue(controller.getCourses().isEmpty());
        assertTrue(controller.getTasks().isEmpty());
        controller.addCourse(new Course("EECS2311", "Software Development"));
        result = launch(new String[]{"-input", input.toString()}, "accept\n1\n", () -> controller);
        assertEquals(0, result.code(), result.errors());
        assertTrue(result.output().contains("no course will be created automatically"));
        assertEquals(1, controller.getCourses().size());
        assertEquals("EECS2311", ((AcademicTask) controller.getTasks().get(0)).getCourse().getCode());
    }

    @Test void unavailableConfigurationInvalidResponseAndProviderFailureDoNotSaveOrExposeSecrets() throws Exception {
        Path input = file("Prepare report");
        for (LLMClient client : new LLMClient[]{null, (s, p) -> "not-json", (s, p) -> "{\"estimatedHours\":-1}",
                (s, p) -> { throw new LLMClientException("secret-key-must-not-appear"); }}) {
            var controller = controller(client);
            var result = launch(new String[]{"-input", input.toString()}, "accept\n", () -> controller);
            assertEquals(1, result.code());
            assertTrue(result.errors().contains(client == null ? "GEMINI_API_KEY" : "valid task proposal"));
            assertFalse(result.errors().contains("secret-key-must-not-appear"));
            assertTrue(controller.getTasks().isEmpty());
            assertFalse(Files.exists(directory.resolve("workspace.json")));
        }
    }

    @Test void startupFailureHasNonzeroExitWithoutPrintingSensitiveExceptionContents() {
        var result = launch(new String[0], "", () -> { throw new IllegalStateException("secret"); });
        assertEquals(1, result.code());
        assertFalse(result.errors().contains("secret"));
    }

    private record Result(int code, String output, String errors) { }
}
