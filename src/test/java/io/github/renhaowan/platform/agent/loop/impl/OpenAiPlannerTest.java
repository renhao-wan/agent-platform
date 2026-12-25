package io.github.renhaowan.platform.agent.loop.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.renhaowan.platform.agent.AgentProperties;
import io.github.renhaowan.platform.aimodel.AiModelConfigService;
import io.github.renhaowan.platform.aimodel.AiModelConfigService.ModelConfig;
import io.github.renhaowan.platform.aimodel.impl.ModelClientFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.retry.support.RetryTemplate;
import reactor.core.publisher.Flux;

class OpenAiPlannerTest {

    private final ModelClientFactory factory = mock(ModelClientFactory.class);
    private final AiModelConfigService configService = mock(AiModelConfigService.class);
    private final OpenAiPlanner planner = new OpenAiPlanner(factory, configService, new AgentProperties());

    private static ModelConfig config(long id, String name, String model, Map<String, Object> extraBody) {
        return new ModelConfig(id, name, "https://example.test", "key-" + id, model, extraBody);
    }

    private void stubClient(ModelConfig config, ChatModel chatModel) {
        ChatClient client = ChatClient.builder(chatModel).build();
        when(factory.chatClient(eq(config), anyInt(), anyInt(), any(RetryTemplate.class)))
                .thenReturn(client);
    }

    private static ChatModel modelWith(Flux<ChatResponse> stream) {
        ChatModel model = mock(ChatModel.class);
        when(model.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("stub").build());
        when(model.stream(any(Prompt.class))).thenReturn(stream);
        return model;
    }

    private static ChatResponse textChunk(String text) {
        return new ChatResponse(List.of(new Generation(
                AssistantMessage.builder().content(text).build())));
    }

    private static List<Message> history() {
        return List.<Message>of(new UserMessage("你好"));
    }

    private static ToolCallback probeTool() {
        ToolDefinition definition = new DefaultToolDefinition("demo_tool", "演示工具", "{\"type\":\"object\"}");
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                return toolInput;
            }
        };
    }

    @Test
    void fallsBackToNextCandidateWhenPrimaryFailsBeforeAnyOutput() {
        ModelConfig primary = config(1, "主模型", "deepseek-flash", Map.of());
        ModelConfig backup = config(2, "备用", "qwen-max", Map.of());
        when(configService.chatCandidates()).thenReturn(List.of(primary, backup));
        stubClient(primary, modelWith(Flux.error(new RuntimeException("500 - upstream error"))));
        stubClient(backup, modelWith(Flux.just(textChunk("备用回答"))));

        List<String> deltas = new ArrayList<>();
        ChatResponse response = planner.decide(history(), List.of(), deltas::add);

        assertThat(response.getResult().getOutput().getText()).isEqualTo("备用回答");
        assertThat(deltas).containsExactly("备用回答");
        verify(factory).chatClient(eq(primary), anyInt(), anyInt(), any(RetryTemplate.class));
        verify(factory).chatClient(eq(backup), anyInt(), anyInt(), any(RetryTemplate.class));
    }

    @Test
    void doesNotFallBackAfterTextAlreadyEmitted() {
        ModelConfig primary = config(1, "主模型", "deepseek-flash", Map.of());
        ModelConfig backup = config(2, "备用", "qwen-max", Map.of());
        when(configService.chatCandidates()).thenReturn(List.of(primary, backup));
        stubClient(primary, modelWith(Flux.concat(Flux.just(textChunk("先说一半")),
                Flux.<ChatResponse>error(new IllegalStateException("连接中断")))));
        ChatModel backupModel = modelWith(Flux.just(textChunk("不应出现")));
        stubClient(backup, backupModel);

        List<String> deltas = new ArrayList<>();
        assertThatThrownBy(() -> planner.decide(history(), List.of(), deltas::add))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("连接中断");
        assertThat(deltas).containsExactly("先说一半");
        verify(factory, never()).chatClient(eq(backup), anyInt(), anyInt(), any(RetryTemplate.class));
        verify(backupModel, never()).stream(any(Prompt.class));
    }

    @Test
    void throwsLastFailureWhenAllCandidatesFail() {
        ModelConfig primary = config(1, "主模型", "deepseek-flash", Map.of());
        ModelConfig backup = config(2, "备用", "qwen-max", Map.of());
        when(configService.chatCandidates()).thenReturn(List.of(primary, backup));
        stubClient(primary, modelWith(Flux.error(new TransientAiException("503 - busy"))));
        stubClient(backup, modelWith(Flux.error(new RuntimeException("401 - invalid api key"))));

        assertThatThrownBy(() -> planner.decide(history(), List.of(), delta -> {
        }))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("401 - invalid api key");
    }

    @Test
    void noCandidatesFailsWithActionableMessage() {
        when(configService.chatCandidates()).thenReturn(List.of());

        assertThatThrownBy(() -> planner.decide(history(), List.of(), delta -> {
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未配置可用的对话模型");
    }

    @Test
    void eachAttemptUsesItsOwnExtraBodyAndToolCallbacks() {
        ModelConfig primary = config(1, "主模型", "deepseek-flash", Map.of("thinking", Map.of("type", "disabled")));
        when(configService.chatCandidates()).thenReturn(List.of(primary));
        List<Prompt> captured = new ArrayList<>();
        ChatModel model = mock(ChatModel.class);
        when(model.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("stub").build());
        when(model.stream(any(Prompt.class))).thenAnswer(invocation -> {
            captured.add(invocation.getArgument(0));
            return Flux.just(textChunk("ok"));
        });
        stubClient(primary, model);
        ToolCallback tool = probeTool();

        planner.decide(history(), List.of(tool), delta -> {
        });

        assertThat(captured).hasSize(1);
        OpenAiChatOptions options = (OpenAiChatOptions) captured.get(0).getOptions();
        assertThat(options.getExtraBody()).containsEntry("thinking", Map.of("type", "disabled"));
        assertThat(options.getInternalToolExecutionEnabled()).isFalse();
        assertThat(options.getToolCallbacks()).hasSize(1);
        assertThat(options.getToolCallbacks().get(0).getToolDefinition().name()).isEqualTo("demo_tool");
    }

    @Test
    void aggregatesToolCallChunksWithoutEmittingDelta() {
        ModelConfig primary = config(1, "主模型", "deepseek-flash", Map.of());
        when(configService.chatCandidates()).thenReturn(List.of(primary));
        AssistantMessage toolCallMessage = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call_1", "function", "demo_tool", "{\"text\":\"x\"}")))
                .build();
        stubClient(primary, modelWith(Flux.just(new ChatResponse(List.of(new Generation(toolCallMessage))))));

        List<String> deltas = new ArrayList<>();
        ChatResponse response = planner.decide(history(), List.of(probeTool()), deltas::add);

        assertThat(deltas).isEmpty();
        assertThat(response.getResult().getOutput().hasToolCalls()).isTrue();
        assertThat(response.getResult().getOutput().getToolCalls().get(0).name()).isEqualTo("demo_tool");
    }

    @Test
    void clientIsReusedUntilConfigChanges() {
        ModelConfig original = config(1, "主模型", "deepseek-flash", Map.of());
        ModelConfig changed = config(1, "主模型", "deepseek-chat", Map.of());
        when(configService.chatCandidates()).thenReturn(List.of(original));
        stubClient(original, modelWith(Flux.just(textChunk("一"))));
        stubClient(changed, modelWith(Flux.just(textChunk("二"))));

        planner.decide(history(), List.of(), delta -> {
        });
        planner.decide(history(), List.of(), delta -> {
        });
        verify(factory, times(1)).chatClient(eq(original), anyInt(), anyInt(), any(RetryTemplate.class));

        when(configService.chatCandidates()).thenReturn(List.of(changed));
        planner.decide(history(), List.of(), delta -> {
        });
        verify(factory, times(1)).chatClient(eq(changed), anyInt(), anyInt(), any(RetryTemplate.class));
    }

    @Test
    void modelNameFollowsPrimaryCandidate() {
        when(configService.chatCandidates()).thenReturn(List.of());
        assertThat(planner.modelName()).isEqualTo("unknown");

        when(configService.chatCandidates()).thenReturn(List.of(
                config(1, "主模型", "deepseek-flash", Map.of()),
                config(2, "备用", "qwen-max", Map.of())));
        assertThat(planner.modelName()).isEqualTo("deepseek-flash");
    }
}
