"use client";

import { useCallback, useEffect, useState } from "react";
import { createCorrelationId, getApiBaseUrl } from "../services/api";

export interface CurrentUser {
  userId: string;
  username: string;
  email: string;
  organizationId?: string;
  roles?: string[];
}

export type FetchCurrentUserResult =
  | { status: "authenticated"; user: CurrentUser }
  | { status: "unauthenticated" }
  | { status: "error"; message: string };

export async function fetchCurrentUser(): Promise<FetchCurrentUserResult> {
  try {
    const response = await fetch(`${getApiBaseUrl()}/auth/me`, {
      headers: {
        "X-Correlation-ID": createCorrelationId(),
      },
      credentials: "include",
    });

    if (response.status === 401) {
      return { status: "unauthenticated" };
    }

    if (!response.ok) {
      return {
        status: "error",
        message: `Failed to verify session (${response.status}).`,
      };
    }

    const data = await response.json();
    return {
      status: "authenticated",
      user: {
        userId: String(data.userId ?? ""),
        username: String(data.username || data.email || "User"),
        email: String(data.email ?? ""),
        organizationId: data.organizationId ? String(data.organizationId) : undefined,
        roles: Array.isArray(data.roles) ? data.roles.map(String) : [],
      },
    };
  } catch (err) {
    return {
      status: "error",
      message: err instanceof Error ? err.message : "Could not reach authentication service.",
    };
  }
}

export function useCurrentUser() {
  const [user, setUser] = useState<CurrentUser | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const refresh = useCallback(async (): Promise<FetchCurrentUserResult> => {
    setLoading(true);
    setError(null);
    const result = await fetchCurrentUser();

    if (result.status === "authenticated") {
      setUser(result.user);
    } else if (result.status === "unauthenticated") {
      setUser(null);
    } else {
      setError(result.message);
    }

    setLoading(false);
    return result;
  }, []);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  return { user, setUser, loading, error, refresh };
}