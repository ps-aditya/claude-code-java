import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionAssistantMessageParam;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessageParam;
import com.openai.models.chat.completions.ChatCompletionTool;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class Main {
    public static void main(String[] args) throws Exception {
        if (args.length < 2 || !"-p".equals(args[0])) {
            System.err.println("Usage: program -p <prompt>");
            System.exit(1);
        }

        String prompt = args[1];

        String apiKey = System.getenv("OPENROUTER_API_KEY");
        String baseUrl = System.getenv("OPENROUTER_BASE_URL");
        if (baseUrl == null || baseUrl.isEmpty()) {
            baseUrl = "https://openrouter.ai/api/v1";
        }

        if (apiKey == null || apiKey.isEmpty()) {
            throw new RuntimeException("OPENROUTER_API_KEY is not set");
        }

        OpenAIClient client = OpenAIOkHttpClient.builder()
                .apiKey(apiKey)
                .baseUrl(baseUrl)
                .build();

        ChatCompletionTool readTool = ChatCompletionTool.builder()
                .function(FunctionDefinition.builder()
                        .name("Read")
                        .description("Read and return the contents of a file")
                        .parameters(FunctionParameters.builder()
                                .putAdditionalProperty("type", JsonValue.from("object"))
                                .putAdditionalProperty("properties", JsonValue.from(Map.of(
                                        "file_path", Map.of(
                                                "type", "string",
                                                "description", "The path to the file to read"
                                        )
                                )))
                                .putAdditionalProperty("required", JsonValue.from(List.of("file_path")))
                                .build()
                        )
                        .build()
                )
                .build();

        // 1. Initialize conversation history with the user's prompt
        List<ChatCompletionMessageParam> messages = new ArrayList<>();
        messages.add(ChatCompletionMessageParam.ofUser(
                com.openai.models.chat.completions.ChatCompletionUserMessageParam.builder()
                        .content(prompt)
                        .build()
        ));

        ObjectMapper mapper = new ObjectMapper();

        // 2. Agent loop
        while (true) {
            // Call the API with the full message history
            ChatCompletion response = client.chat().completions().create(
                    ChatCompletionCreateParams.builder()
                            .model("anthropic/claude-haiku-4.5")
                            .messages(messages)
                            .addTool(readTool)
                            .build()
            );

            if (response.choices().isEmpty()) {
                throw new RuntimeException("no choices in response");
            }

            var choice = response.choices().get(0);
            var message = choice.message();

            // 3. Add assistant's response to history
            messages.add(ChatCompletionMessageParam.ofAssistant(
                    ChatCompletionAssistantMessageParam.builder()
                            .content(message.content().orElse(""))
                            .toolCalls(message.toolCalls().orElse(List.of()))
                            .build()
            ));

            // 4. Check for tool calls — if none, we're done
            var toolCalls = message.toolCalls();
            if (toolCalls.isEmpty() || toolCalls.get().isEmpty()) {
                System.out.print(message.content().orElse(""));
                return;
            }

            // 5. Execute each tool call and add results to history
            for (var toolCall : toolCalls.get()) {
                String functionName = toolCall.function().name();
                String arguments = toolCall.function().arguments();

                System.err.println("Tool call: " + functionName + " args: " + arguments);

                String result;
                if ("Read".equals(functionName)) {
                    JsonNode argsNode = mapper.readTree(arguments);
                    String filePath = argsNode.get("file_path").asText();
                    result = Files.readString(Paths.get(filePath));
                } else {
                    result = "Unknown tool: " + functionName;
                }

                // Add tool result to history
                messages.add(ChatCompletionMessageParam.ofTool(
                        ChatCompletionToolMessageParam.builder()
                                .toolCallId(toolCall.id())
                                .content(result)
                                .build()
                ));
            }
            // Loop continues — model will see tool results and respond again
        }
    }
}