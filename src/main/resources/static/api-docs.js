"use strict";
const form = document.getElementById("docs-auth-form");
const input = document.getElementById("docs-token");
const status = document.getElementById("docs-status");
const forget = document.getElementById("docs-forget");
let token = "";
forget.addEventListener("click", () => { token = ""; location.reload(); });
form.addEventListener("submit", async (event) => {
  event.preventDefault();
  const supplied = input.value;
  input.value = "";
  if (!supplied) return;
  const submit = form.querySelector("button[type=submit]");
  submit.disabled = true;
  status.textContent = "Opening protected specification…";
  try {
    const response = await fetch("/v3/api-docs", {
      headers: { Authorization: `Bearer ${supplied}` }, cache: "no-store", redirect: "error",
    });
    if (!response.ok) throw new Error(response.status === 401 ? "Administrator token was rejected" : `Request failed (${response.status})`);
    const spec = await response.json();
    // Never accept an externally routed server URL from the generated spec.
    spec.servers = [{ url: location.origin }];
    token = supplied;
    SwaggerUIBundle({
      dom_id: "#swagger-ui", spec, validatorUrl: null, persistAuthorization: false, showMutatedRequest: false,
      requestInterceptor(request) {
        const target = new URL(request.url, location.origin);
        if (target.origin !== location.origin || !target.pathname.startsWith("/api/"))
          throw new Error("Only same-origin InsightFeed API requests are allowed");
        request.headers = { ...request.headers, Authorization: `Bearer ${token}` };
        request.credentials = "same-origin";
        request.redirect = "error";
        return request;
      },
    });
    form.hidden = true;
    forget.hidden = false;
    status.textContent = "Authenticated for this page only. API operations can modify data; use Try it out deliberately.";
  } catch (error) {
    token = "";
    status.textContent = error.message || "Could not open documentation";
  } finally { submit.disabled = false; }
});

// Do not let a slow-loading Swagger bundle submit the form before listeners are installed.
if (typeof SwaggerUIBundle === "function") {
  input.disabled = false;
  form.querySelector("button[type=submit]").disabled = false;
} else {
  status.textContent = "Documentation assets could not load. Reload to try again.";
}
