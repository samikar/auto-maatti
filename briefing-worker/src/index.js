const MAX_BODY_BYTES = 150_000;
const MAX_ARTICLE_CHARS = 30_000;

export default {
  async fetch(request, env) {
    if (request.method === "GET" && new URL(request.url).pathname === "/health") {
      return Response.json({ ok: true });
    }
    if (request.method !== "POST" || new URL(request.url).pathname !== "/briefing") {
      return new Response("Not found", { status: 404 });
    }
    if (!env.AUTO_MAATTI_CLIENT_TOKEN || request.headers.get("Authorization") !== `Bearer ${env.AUTO_MAATTI_CLIENT_TOKEN}`) {
      return new Response("Unauthorized", { status: 401 });
    }
    if (!env.OPENAI_API_KEY) return new Response("Server is not configured", { status: 503 });

    const length = Number(request.headers.get("Content-Length") || 0);
    if (length > MAX_BODY_BYTES) return new Response("Request too large", { status: 413 });

    try {
      const input = await request.json();
      validate(input);
      const script = await createScript(input, env);
      const speech = await fetch("https://api.openai.com/v1/audio/speech", {
        method: "POST",
        headers: openAiHeaders(env),
        body: JSON.stringify({
          model: env.OPENAI_SPEECH_MODEL || "tts-1-hd",
          voice: env.OPENAI_VOICE || "sage",
          input: script.slice(0, 4000),
          response_format: "mp3",
        }),
      });
      if (!speech.ok) throw new Error(`Speech API ${speech.status}: ${(await speech.text()).slice(0, 500)}`);
      return new Response(speech.body, {
        headers: {
          "Content-Type": "audio/mpeg",
          "Cache-Control": input.kind === "news" ? "private, max-age=1800" : "private, max-age=900",
          "X-Auto-Maatti-AI-Voice": "true",
        },
      });
    } catch (error) {
      console.error(error);
      return new Response("Briefing generation failed", { status: 502 });
    }
  },
};

function validate(input) {
  if (!input || !["news", "weather"].includes(input.kind)) throw new Error("Invalid briefing kind");
  if (!["fi-FI", "en-GB"].includes(input.language)) throw new Error("Invalid language");
  if (input.kind === "news" && typeof input.headline !== "string") throw new Error("Missing headline");
  if (input.kind === "weather" && !Number.isFinite(input.temperatureC)) throw new Error("Missing temperature");
}

async function createScript(input, env) {
  const language = input.language === "fi-FI" ? "Finnish" : "English";
  const facts = input.kind === "news"
    ? {
        source: "Yle",
        headline: input.headline.slice(0, 500),
        feedSummary: text(input.summary, 2000),
        extractedArticle: text(input.articleText, MAX_ARTICLE_CHARS),
      }
    : {
        source: "Finnish Meteorological Institute (FMI)",
        currentLocation: text(input.locationName, 200) || null,
        currentTemperatureC: input.temperatureC,
        currentWindMs: input.windMs ?? null,
        forecastTimeUtcMillis: input.forecastAtMillis,
        upcoming: Array.isArray(input.upcoming) ? input.upcoming.slice(0, 8) : [],
      };
  const instructions = input.kind === "news"
    ? `Write a natural spoken news briefing in ${language}, lasting about 60 to 90 seconds. Never include sports news, sports results, athlete news, team news, motorsports, or sports-related details. State that the source is Yle. Explain what happened and why it matters. Use short, varied sentences and natural pauses. Remove picture captions, photo credits, bylines, navigation, promotional text, duplicate passages, and reader instructions. Never invent or infer facts that are absent. If article text is sparse, make the briefing shorter instead of adding facts. Return only the words to be spoken.`
    : `Write a natural spoken weather briefing in ${language}, lasting at most 35 seconds. Use only the supplied FMI measurements. Begin by naming the driver's current location and describing what the weather is currently like there. If the location name is unavailable, say "the driver's current location" naturally in the requested language. Then explain clearly how the weather will change during the coming hours. Do not recite every data point if conditions barely change. Temperatures are Celsius, wind is metres per second, and timestamps are Unix milliseconds in UTC. Return only the words to be spoken.`;

  const response = await fetch("https://api.openai.com/v1/responses", {
    method: "POST",
    headers: openAiHeaders(env),
    body: JSON.stringify({
      model: env.OPENAI_TEXT_MODEL || "gpt-4o-mini",
      instructions,
      input: JSON.stringify(facts),
      max_output_tokens: input.kind === "news" ? 700 : 300,
    }),
  });
  if (!response.ok) throw new Error(`Responses API ${response.status}: ${(await response.text()).slice(0, 500)}`);
  const result = await response.json();
  const output = result.output_text || result.output?.flatMap(item => item.content || [])
    .find(item => item.type === "output_text")?.text;
  if (!output || output.length < 20) throw new Error("Responses API returned no usable script");
  return output;
}

function openAiHeaders(env) {
  return { "Authorization": `Bearer ${env.OPENAI_API_KEY}`, "Content-Type": "application/json" };
}

function text(value, limit) {
  return typeof value === "string" ? value.replace(/\s+/g, " ").trim().slice(0, limit) : null;
}
