package com.swu.atch.ai.client;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.messages.*;
import com.swu.atch.ai.dto.request.TaskDecompositionRequest;
import com.swu.atch.ai.dto.response.TimePredictionResult.ClaudeStatus;
import com.swu.atch.ai.service.AiJson;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;

class StructuredClaudeGatewayTest {
    private final AnthropicClient client = mock(AnthropicClient.class, RETURNS_DEEP_STUBS);
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    private final StructuredClaudeGateway gateway =
            new StructuredClaudeGateway(
                    new StaticListableBeanFactory(Map.of("client", client))
                            .getBeanProvider(AnthropicClient.class),
                    true,
                    "fixture-model",
                    new AiJson(json),
                    json);
    private final UUID id = UUID.randomUUID();

    private ClaudeGateway.Context context() {
        return new ClaudeGateway.Context(id, "작업", null, null, 10, 10, null, List.of());
    }

    private Message response(String text, StopReason stop) {
        var message = mock(Message.class);
        when(message.stopReason()).thenReturn(Optional.of(stop));
        when(message.content())
                .thenReturn(
                        List.of(
                                ContentBlock.ofText(
                                        TextBlock.builder()
                                                .text(text)
                                                .citations(List.of())
                                                .build())));
        return message;
    }

    private void respond(String text, StopReason reason) {
        var message = response(text, reason);
        when(client.messages().create(any(MessageCreateParams.class))).thenReturn(message);
    }

    @Test
    void sendsSchemaAndPreservesOnlyValidAdvice() {
        respond(
                "{\"items\":[{\"draftId\":\""
                        + id
                        + "\",\"factor\":1.1,\"reasonCodes\":[\"BASELINE_RETAINED\"]}]}",
                StopReason.END_TURN);
        assertThat(gateway.predict(List.of(context())).get(id).factor()).isEqualTo(1.1);
        verify(client.messages())
                .create(
                        argThat(
                                (MessageCreateParams p) ->
                                        p.outputConfig().orElseThrow().format().isPresent()
                                                && p.system().isEmpty()
                                                && p.maxTokens() == 512));
    }

    @Test
    void rejectsTruncationBeforeParsingEvenValidLookingJson() {
        respond("{}", StopReason.MAX_TOKENS);
        assertThatThrownBy(() -> gateway.predict(List.of(context())))
                .isInstanceOfSatisfying(
                        AiProviderException.class,
                        e -> assertThat(e.status()).isEqualTo(ClaudeStatus.TRUNCATED));
    }

    @Test
    void rejectsRefusalAndUnknownItemIdentity() {
        respond("{}", StopReason.REFUSAL);
        assertThatThrownBy(() -> gateway.predict(List.of(context())))
                .isInstanceOfSatisfying(
                        AiProviderException.class,
                        e -> assertThat(e.status()).isEqualTo(ClaudeStatus.REFUSED));
        respond("{\"items\":[{\"draftId\":\"" + UUID.randomUUID() + "\"}]}", StopReason.END_TURN);
        assertThatThrownBy(() -> gateway.predict(List.of(context())))
                .isInstanceOf(AiProviderException.class);
    }

    @Test
    void invalidRangeIsAnIndividualFailure() {
        respond(
                "{\"items\":[{\"draftId\":\""
                        + id
                        + "\",\"factor\":3,\"reasonCodes\":[\"BASELINE_RETAINED\"]}]}",
                StopReason.END_TURN);
        assertThat(gateway.predict(List.of(context()))).containsEntry(id, null);
    }

    static Stream<Arguments> decompositionExamples() {
        return Stream.of(
                Arguments.of("방 대청소", "겨울옷 꺼내야하고 이불도 세탁해서 바꿔야하고.. 싹 청소 해야하는데 뭐부터 하지", null,
                        List.of("쓰던 이불을 걷어 세탁 시작하기", "겨울옷을 꺼내 종류별로 정리하기",
                                "물건을 제자리에 두고 높은 곳부터 먼지 닦기", "바닥을 쓸고 닦기", "이불을 말린 뒤 침구 교체하기")),
                Arguments.of("기획안 작성", "레퍼런스부터 찾아야할듯", "검토할 때 빠진 항목을 확인해 주세요.",
                        List.of("유사 기획안을 찾아 참고할 구성과 아이디어 메모하기", "기획 목적과 핵심 제안을 정해 목차 잡기",
                                "목차별 제안 내용과 실행 방법을 채워 초안 만들기", "제안이 목적에 맞는지 확인하고 빠진 항목 보완하기")),
                Arguments.of("택배 가져오기", null, null, List.of("택배 가져오기")));
    }

    @ParameterizedTest
    @MethodSource("decompositionExamples")
    void separatesDecompositionInstructionsFromInputAndPreservesTitleOrder(
            String title, String description, String memo, List<String> titles) {
        var day = LocalDate.of(2026, 10, 29);
        var input = new TaskDecompositionRequest(id, title, description, day, null, day, null, true, memo);
        respond(json.writeValueAsString(Map.of("titles", titles)), StopReason.END_TURN);

        assertThat(gateway.decompose(input)).containsExactlyElementsOf(titles);

        var capture = ArgumentCaptor.forClass(MessageCreateParams.class);
        verify(client.messages()).create(capture.capture());
        var params = capture.getValue();
        assertThat(params.system().orElseThrow().asString())
                .contains("일반적인 수행 과정", "다음 단계에서 활용할 중간 결과", "사용자가 지정한 순서를 우선",
                        "입력에 근거가 있을 때만", "최대 5개", "세탁 시작하기", "아이디어 메모하기", "택배 가져오기");
        assertThat(params.messages()).hasSize(1);
        assertThat(json.readTree(params.messages().getFirst().content().asString()))
                .isEqualTo(json.readTree(json.writeValueAsString(input)));
        assertThat(params.outputConfig().orElseThrow().format()).isPresent();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void decompositionAcceptsTitlesAtBothLimits(int size) {
        var titles = List.of("자료 모으기", "자료 정리하기", "초안 쓰기", "초안 검토하기", "제출하기")
                .subList(0, size);
        respond(json.writeValueAsString(Map.of("titles", titles)), StopReason.END_TURN);
        assertThat(gateway.decompose(decompositionRequest())).containsExactlyElementsOf(titles);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 6})
    void decompositionRejectsOutOfRangeTitles(int size) {
        respond(json.writeValueAsString(Map.of("titles", Collections.nCopies(size, "작업"))),
                StopReason.END_TURN);
        assertThatThrownBy(() -> gateway.decompose(decompositionRequest()))
                .isInstanceOfSatisfying(AiProviderException.class,
                        e -> assertThat(e.status()).isEqualTo(ClaudeStatus.INVALID_RESPONSE));
    }

    private TaskDecompositionRequest decompositionRequest() {
        var day = LocalDate.of(2026, 10, 29);
        return new TaskDecompositionRequest(
                id, "기획", "기획안 작성", day, null, day, null, true, "검토 의견을 꼭 반영해 주세요.");
    }

    @Test
    void distinguishesTimeoutFromNetworkFailure() {
        assertThat(AiProviderException.ioStatus(new java.net.SocketTimeoutException()))
                .isEqualTo(ClaudeStatus.TIMEOUT);
        assertThat(AiProviderException.ioStatus(new java.net.UnknownHostException()))
                .isEqualTo(ClaudeStatus.UNAVAILABLE);
    }
}
