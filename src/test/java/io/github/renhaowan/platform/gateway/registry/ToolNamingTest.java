package io.github.renhaowan.platform.gateway.registry;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ToolNamingTest {

    @Test
    void operationKeyIgnoresPathParameterNamesAndNormalizesMethodAndSlash() {
        String first = ToolNaming.operationKey("post", "/api/v1/bookings/{bookingId}/cancel/");
        String second = ToolNaming.operationKey("POST", "/api//v1/bookings/{id}/cancel");

        assertThat(first).isEqualTo("POST /api/v1/bookings/{}/cancel");
        assertThat(second).isEqualTo(first);
    }

    @Test
    void modelNamePrefixesSourceNamespaceAndConvertsCamelCaseToSnakeCase() {
        String name = ToolNaming.modelName("booking", "GET /api/v1/rooms",
                "searchAvailableRooms", "get", "/api/v1/rooms");

        assertThat(name).isEqualTo("booking__search_available_rooms");
    }

    @Test
    void sameOperationIdFromDifferentSourcesProducesDifferentNames() {
        String booking = ToolNaming.modelName("booking", "POST /api/bookings",
                "create", "post", "/api/bookings");
        String expense = ToolNaming.modelName("expense", "POST /api/expenses",
                "create", "post", "/api/expenses");

        assertThat(booking).isEqualTo("booking__create");
        assertThat(expense).isEqualTo("expense__create");
    }

    @Test
    void missingOrNonAsciiOperationIdFallsBackToMethodAndPath() {
        assertThat(ToolNaming.modelName("booking", "GET /api/v1/bookings/{}",
                null, "get", "/api/v1/bookings/{id}"))
                .isEqualTo("booking__get_api_v1_bookings_id");
        assertThat(ToolNaming.modelName("booking", "GET /api/v1/rooms",
                "查询会议室", "get", "/api/v1/rooms"))
                .isEqualTo("booking__get_api_v1_rooms");
    }

    @Test
    void sourceKeyIsNormalizedToSnakeNamespace() {
        assertThat(ToolNaming.modelName("iot-pillot", "GET /api/users",
                "listUsers", "get", "/api/users"))
                .isEqualTo("iot_pillot__list_users");
    }

    @Test
    void reservedPlatformSourceCannotOwnBuiltinNamespace() {
        String name = ToolNaming.modelName("platform", "GET /api/x",
                "recallHistory", "get", "/api/x");

        assertThat(name).startsWith("platform_").doesNotStartWith("platform__");
    }

    @Test
    void overlyLongNameIsTruncatedWithStableHashAndStaysWithin64Chars() {
        String operationId = "very_long_operation_name_that_will_definitely_exceed_the_openai_function_name_limit";
        String first = ToolNaming.modelName("iot-pillot", "GET /api/v1/records",
                operationId, "get", "/api/v1/records");
        String again = ToolNaming.modelName("iot-pillot", "GET /api/v1/records",
                operationId, "get", "/api/v1/records");
        String otherEndpoint = ToolNaming.modelName("iot-pillot", "POST /api/v1/records",
                operationId, "post", "/api/v1/records");

        assertThat(first).isEqualTo(again);
        assertThat(first).hasSizeLessThanOrEqualTo(64).matches("[a-z0-9_]+");
        assertThat(otherEndpoint).hasSizeLessThanOrEqualTo(64).isNotEqualTo(first);
    }

    @Test
    void disambiguateAppendsHashAndRespectsLengthLimit() {
        String base = "booking__" + "a".repeat(55);
        String disambiguated = ToolNaming.disambiguate(base, "booking", "GET /a");

        assertThat(disambiguated).hasSize(64).matches("[a-z0-9_]+");
        assertThat(ToolNaming.disambiguate(base, "booking", "GET /a")).isEqualTo(disambiguated);
        assertThat(ToolNaming.disambiguate(base, "booking", "GET /b")).isNotEqualTo(disambiguated);
    }
}
