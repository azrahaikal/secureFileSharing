const API_BASE_URL =
  process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080/api/v1";

export async function apiFetch<T>(
  path: string,
  init: RequestInit = {}
): Promise<T> {
  const correlationId = crypto.randomUUID();
  const headers = new Headers(init.headers);

  if (!headers.has("X-Correlation-ID")) {
    headers.set("X-Correlation-ID", correlationId);
  }
  if (init.body && !headers.has("Content-Type") && !(init.body instanceof FormData)) {
    headers.set("Content-Type", "application/json");
  }

  const response = await fetch(`${API_BASE_URL}${path}`, {
    ...init,
    headers,
    credentials: "include",
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => null);
    throw new Error(
      errorBody?.message ?? `Request failed with status ${response.status}`
    );
  }

  return response.json() as Promise<T>;
}