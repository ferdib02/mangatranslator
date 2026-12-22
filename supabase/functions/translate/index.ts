import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);

  const authorization = req.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json({ error: "Authentication required" }, 401);

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY");
  const geminiKey = Deno.env.get("GEMINI_API_KEY");
  if (!supabaseUrl || !anonKey || !geminiKey) {
    return json({ error: "Cloud translation is not configured" }, 503);
  }

  const supabase = createClient(supabaseUrl, anonKey, {
    global: { headers: { Authorization: authorization } },
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const { data: { user }, error: authError } = await supabase.auth.getUser();
  if (authError || !user) return json({ error: "Invalid session" }, 401);

  let payload: { text?: unknown; sourceLanguage?: unknown; targetLanguage?: unknown };
  try {
    payload = await req.json();
  } catch {
    return json({ error: "Invalid JSON body" }, 400);
  }

  const text = typeof payload.text === "string" ? payload.text.trim() : "";
  const sourceLanguage = typeof payload.sourceLanguage === "string" ? payload.sourceLanguage : "auto";
  const targetLanguage = typeof payload.targetLanguage === "string" ? payload.targetLanguage : "";
  if (!text || text.length > 12000 || !targetLanguage || targetLanguage.length > 16 ||
      sourceLanguage.length > 16) {
    return json({ error: "Invalid text or language parameters" }, 400);
  }

  const model = Deno.env.get("GEMINI_MODEL") ?? "gemini-2.0-flash";
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 25000);
  try {
    const response = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json", "x-goog-api-key": geminiKey },
        signal: controller.signal,
        body: JSON.stringify({
          contents: [{
            role: "user",
            parts: [{
              text: `Translate the following OCR text from ${sourceLanguage} to ${targetLanguage}. Preserve meaning, names, tone and line breaks. Return only the translation.\n\n${text}`,
            }],
          }],
          generationConfig: { temperature: 0.2 },
        }),
      },
    );
    if (!response.ok) {
      // Do not forward provider response bodies; they may contain sensitive details.
      return json({ error: "Translation provider error" }, 502);
    }
    const result = await response.json();
    const translation = result?.candidates?.[0]?.content?.parts
      ?.map((part: { text?: string }) => part.text ?? "").join("").trim();
    if (!translation) return json({ error: "Empty translation result" }, 502);

    // Usage accounting is server-side; apply quotas/rate limits before production launch.
    const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
    if (serviceKey) {
      const admin = createClient(supabaseUrl, serviceKey, {
        auth: { persistSession: false, autoRefreshToken: false },
      });
      await admin.from("translation_usage").insert({
        user_id: user.id,
        provider: "gemini",
        character_count: text.length,
      });
    }
    return json({ translation, provider: "gemini" });
  } catch {
    return json({ error: "Translation request failed or timed out" }, 502);
  } finally {
    clearTimeout(timeout);
  }
});
