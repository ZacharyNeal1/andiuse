import os

backend_dir = r"C:\Users\zachn\Desktop\Local Codex\andiuse\backend\src"

# 1. policy.ts
policy_path = os.path.join(backend_dir, "policy.ts")
with open(policy_path, "r", encoding="utf-8") as f:
    policy_content = f.read()

policy_content = policy_content.replace("model: 'gemini-3.5-flash',", "model: 'gpt-5.6-luna',")
policy_content = policy_content.replace("inputPrice: 75, cachedPrice: 20, cacheWritePrice: 100, outputPrice: 300,", "inputPrice: 200, cachedPrice: 20, cacheWritePrice: 250, outputPrice: 1200,")
policy_content = policy_content.replace("maxInputTokens: 64_000,", "maxInputTokens: 1_000_000,")
policy_content = policy_content.replace("maxBody: 5_700_000,", "maxBody: 10_000_000,")

with open(policy_path, "w", encoding="utf-8", newline="\n") as f:
    f.write(policy_content)
print("Updated policy.ts")

# 2. openai.ts
openai_path = os.path.join(backend_dir, "openai.ts")
with open(openai_path, "r", encoding="utf-8") as f:
    openai_content = f.read()

new_token_limit = """export function localInputTokenLimit(plan: Plan): number | null {
  if (isAgentPlan(plan)) {
    // Gemini 3.5 Flash / Flash-Lite processes an image at a flat ~258 tokens and supports a 1M token context window.
    // Do NOT reject requests based on raw base64 byte length or legacy small-context token ceilings.
    const imageTokens = (plan as Record<string, unknown>).screenshot ? 258 : 0;
    const textBytes = Buffer.byteLength(agentPrompt(plan) + SYSTEM_PROMPT, 'utf8');
    const limit = Math.ceil(textBytes / 3.5) + imageTokens + 512;
    return limit <= POLICY.maxInputTokens ? limit : null;
  }
  if (plan.screenshot && !staticPng(plan.screenshot)) return null;
  if (!plan.screenshot && !isStructured(plan)) return null;

  const imageTokens = plan.screenshot ? 3_001 : 0;
  const input = modelInput(plan);
  const withoutImage = { ...input, input: input.input.map(message => ({ ...message,
    content: message.content.filter(content => content.type !== 'input_image') })) };
  const limit = Buffer.byteLength(JSON.stringify(withoutImage), 'utf8') + imageTokens + 4_096;
  return limit <= POLICY.maxInputTokens ? limit : null;
}"""

start_marker = "export function localInputTokenLimit(plan: Plan): number | null {"
end_marker = "export const reservationCost"
start_idx = openai_content.find(start_marker)
end_idx = openai_content.find(end_marker)
if start_idx != -1 and end_idx != -1:
    openai_content = openai_content[:start_idx] + new_token_limit + "\n\n" + openai_content[end_idx:]

with open(openai_path, "w", encoding="utf-8", newline="\n") as f:
    f.write(openai_content)
print("Updated openai.ts")
