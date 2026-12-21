package cloud.cholewa.water.api;

import cloud.cholewa.water.command.ValveCommandService;
import cloud.cholewa.water.config.ExceptionHandlerConfig;
import cloud.cholewa.water.infrastructure.error.ValveException;
import cloud.cholewa.water.model.CounterReply;
import cloud.cholewa.water.model.PressureHistoryReply;
import cloud.cholewa.water.model.ValveCommandReply;
import cloud.cholewa.water.model.ValveReply;
import cloud.cholewa.water.service.PressureHistoryService;
import cloud.cholewa.water.service.ValveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.Mockito.when;

//The JSON of GET /valve is the contract of the water page of the dashboard (HAS-316), so the bodies are written out
@WebFluxTest(ValveController.class)
@Import(ExceptionHandlerConfig.class)
class ValveControllerTest {

    @Autowired
    private WebTestClient webTestClient;

    @MockitoBean
    private ValveService valveService;

    @MockitoBean
    private ValveCommandService valveCommandService;

    @MockitoBean
    private PressureHistoryService pressureHistoryService;

    //GET /pressure/history (HAS-618): the contract of the pressure chart of the dashboard - bar with two decimals
    @Test
    void should_answer_the_history_of_the_pressure() {
        final LocalDateTime from = LocalDateTime.of(2026, 12, 20, 0, 0);
        when(pressureHistoryService.history("2026-12-20T00:00", "2026-12-21T00:00"))
            .thenReturn(Mono.just(new PressureHistoryReply(from, from.plusDays(1), 300, List.of(
                new PressureHistoryReply.Point(from, new BigDecimal("3.10"), new BigDecimal("4.97"),
                    new BigDecimal("4.34"))))));

        webTestClient.get()
            .uri("/pressure/history?from=2026-12-20T00:00&to=2026-12-21T00:00")
            .exchange()
            .expectStatus().isOk()
            .expectBody().json("""
                {"from": "2026-12-20T00:00:00", "to": "2026-12-21T00:00:00", "bucketSeconds": 300,
                 "points": [{"at": "2026-12-20T00:00:00", "min": 3.10, "max": 4.97, "avg": 4.34}]}
                """, JsonCompareMode.STRICT);
    }

    @Test
    void should_refuse_a_range_of_the_pressure_with_its_code() {
        when(pressureHistoryService.history(null, null))
            .thenReturn(Mono.error(ValveException.invalidRange("from is required")));

        webTestClient.get()
            .uri("/pressure/history")
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody().jsonPath("$.errors[0].code").isEqualTo("INVALID_RANGE");
    }

    //POST /valve (HAS-321): 202 with what was taken - taken is not done, the read says when it was confirmed
    @Test
    void should_take_a_command() {
        when(valveCommandService.command("close", "dashboard"))
            .thenReturn(Mono.just(new ValveCommandReply("close", "dashboard", LocalDateTime.of(2026, 11, 5, 18, 5, 1))));

        webTestClient.post()
            .uri("/valve?state=close&source=dashboard")
            .exchange()
            .expectStatus().isAccepted()
            .expectBody().json("""
                {"state": "close", "source": "dashboard", "commandedAt": "2026-11-05T18:05:01"}
                """, JsonCompareMode.STRICT);
    }

    @Test
    void should_refuse_a_command_with_the_code_of_its_cause() {
        when(valveCommandService.command(null, "dashboard"))
            .thenReturn(Mono.error(ValveException.invalidCommand("The state is open or close, not null")));
        when(valveCommandService.command("open", "dashboard"))
            .thenReturn(Mono.error(ValveException.deviceFailed(500)));

        webTestClient.post()
            .uri("/valve?source=dashboard")
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody().jsonPath("$.errors[0].code").isEqualTo("INVALID_COMMAND");

        webTestClient.post()
            .uri("/valve?state=open&source=dashboard")
            .exchange()
            .expectStatus().isEqualTo(502)
            .expectBody()
            .jsonPath("$.errors[0].code").isEqualTo("DEVICE_FAILED")
            .jsonPath("$.errors[0].details").isEqualTo("The water valve refused the command with 500");
    }

    @Test
    void should_answer_the_valve() {
        final LocalDateTime at = LocalDateTime.of(2026, 11, 4, 19, 51, 20);
        when(valveService.current())
            .thenReturn(Mono.just(new ValveReply("open", 12.0, 4.95, 12.9, new CounterReply(61.666, at), at, false)));

        webTestClient.get()
            .uri("/valve")
            .exchange()
            .expectStatus().isOk()
            .expectBody().json("""
                {
                  "state": "open",
                  "flowRate": 12.0,
                  "pressure": 4.95,
                  "temperature": 12.9,
                  "counter": {"total": 61.666, "measuredAt": "2026-11-04T19:51:20"},
                  "measuredAt": "2026-11-04T19:51:20",
                  "lastCommandConfirmed": false
                }
                """, JsonCompareMode.STRICT);
    }

    //missing is never off: a value not known is left out, not written as null
    @Test
    void should_leave_out_what_is_not_known() {
        when(valveService.current()).thenReturn(Mono.just(new ValveReply(null, null, null, null, null, null, null)));

        webTestClient.get()
            .uri("/valve")
            .exchange()
            .expectStatus().isOk()
            .expectBody().json("{}", JsonCompareMode.STRICT);
    }

    @Test
    void should_refuse_with_the_code_of_its_cause() {
        when(valveService.current()).thenReturn(Mono.error(ValveException.notFound()));

        webTestClient.get()
            .uri("/valve")
            .exchange()
            .expectStatus().isNotFound()
            .expectBody().jsonPath("$.errors[0].code").isEqualTo("NOT_FOUND_VALVE");

        when(valveService.current()).thenReturn(Mono.error(ValveException.registryUnavailable()));

        webTestClient.get()
            .uri("/valve")
            .exchange()
            .expectStatus().isEqualTo(503)
            .expectBody().jsonPath("$.errors[0].code").isEqualTo("REGISTRY_UNAVAILABLE");
    }
}
