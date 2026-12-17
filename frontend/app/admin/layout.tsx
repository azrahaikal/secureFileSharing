"use client";

import { useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import { createCorrelationId, getApiBaseUrl } from "../../services/api";

export default function AdminLayout({
  children,
}: {
  children: React.ReactNode;
}) {
  const router = useRouter();
  const [authorized, setAuthorized] = useState(false);

  useEffect(() => {
    let active = true;

    async function verifyAdmin() {
      try {
        const res = await fetch(`${getApiBaseUrl()}/auth/me`, {
          headers: { "X-Correlation-ID": createCorrelationId() },
          credentials: "include",
        });

        if (res.status === 401) {
          if (active) router.replace("/login");
          return;
        }

        if (!res.ok) {
          if (active) router.replace("/");
          return;
        }

        const meData = await res.json();
        const roles: string[] = Array.isArray(meData?.roles)
          ? meData.roles.map(String)
          : [];

        if (!roles.includes("INTERNAL_ADMIN")) {
          if (active) router.replace("/");
          return;
        }

        if (active) setAuthorized(true);
      } catch {
        if (active) router.replace("/");
      }
    }

    void verifyAdmin();
    return () => {
      active = false;
    };
  }, [router]);

  if (!authorized) {
    return (
      <main className="flex min-h-screen items-center justify-center bg-gray-50 px-4">
        <p className="text-sm text-gray-600">Checking admin access...</p>
      </main>
    );
  }

  return <>{children}</>;
}