package com.planpilot.eval;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.planpilot.eval.EvalTestSupport.*;

class EvalCommandContractTest {
    @Test void schemaCoversEveryActualOperationAndRequiresItsOwnArguments() {
        for (String op : EvalToolRegistry.TOOLS.keySet()) assertNotNull(EvalCommandContract.repairSchema(op));
        assertEquals(java.util.List.of("Missing question"), EvalCommandContract.problems("clarify", node("{}")));
        assertEquals(java.util.List.of("Missing startDate"),
                EvalCommandContract.problems("generate_schedule", node("{\"endDate\":\"2026-12-05\"}")));
        var schema = JSON.valueToTree(EvalCommandContract.repairSchema("add_availability"));
        var fields = schema.path("anyOf").get(0).path("properties").path("arguments");
        assertEquals(node("[\"start\",\"end\",\"type\"]"), fields.path("required"));
        assertFalse(fields.path("additionalProperties").asBoolean());
        assertEquals("clarify", schema.path("anyOf").get(1).path("properties").path("operation").path("enum").get(0).asText());
    }

    @Test void rejectsWrongTypesUnrelatedFieldsAndConditionalMissingDetails() {
        assertFalse(EvalCommandContract.problems("add_availability", node("{\"startDate\":\"2026-12-04\",\"status\":\"AVAILABLE\"}")).isEmpty());
        assertEquals(java.util.List.of("Missing hours"), EvalCommandContract.problems("record_progress", node("{\"session\":\"real-id\",\"status\":\"PARTIAL\"}")));
        assertTrue(EvalCommandContract.problems("record_progress", node("{\"session\":\"real-id\",\"status\":\"SKIPPED\"}")).isEmpty());
        assertEquals(java.util.List.of("Invalid hours"), EvalCommandContract.problems("record_progress", node("{\"session\":\"real-id\",\"status\":\"PARTIAL\",\"hours\":\"1\"}")));
        assertTrue(EvalCommandContract.problems("recover", node("{\"action\":\"ADD_AVAILABILITY\"}")).contains("Missing start"));
        assertTrue(EvalCommandContract.problems("add_task", node("{\"title\":\"Read\",\"deadline\":\"2026-12-05T17:00\",\"estimatedHours\":2,\"difficulty\":2,\"importance\":\"MEDIUM\",\"kind\":\"ACADEMIC\"}")).contains("Missing course"));
    }
}
