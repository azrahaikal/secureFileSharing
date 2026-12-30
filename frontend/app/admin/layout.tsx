"use client";

import { useEffect, useState } from "react";
import { usePathname, useRouter } from "next/navigation";
import { createCorrelationId, getApiBaseUrl } from "../../services/api";

export default function AdminLayout({
  children,
}: {
  children: React.ReactNode;
}) {
  const router = useRouter();
  const pathname = usePathname();
  const [status, setStatus] = useState<"checking" | "authorized" | "denied">("checking");
  const [detail, setDetail] = useState<string>("");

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
          if (active) {
            setDetail(`/auth/me returned ${res.status}`);
            setStatus("denied");
          }
          return;
        }

        const meData = await res.json();
        const roles: string[] = Array.isArray(meData?.roles)
          ? meData.roles.map((r: unknown) => String(r).toUpperCase())
          : [];

        const isAdmin = roles.includes("INTERNAL_ADMIN") || roles.includes("SUPER_ADMIN");
        const isApprover = roles.includes("APPROVER");

        if (!isAdmin && !isApprover) {
          if (active) {
            setDetail("You do not have permission to view this page.");
            setStatus("denied");
          }
          return;
        }

        if (!isAdmin && isApprover && !pathname.startsWith("/admin/approvals")) {
          if (active) router.replace("/admin/approvals");
          return;
        }

        if (active) setStatus("authorized");
      } catch (err) {
        if (active) {
          setDetail(err instanceof Error ? err.message : "Failed to verify session");
          setStatus("denied");
        }
      }
    }

    void verifyAdmin();
    return () => {
      active = false;
    };
  }, [router, pathname]);

  return (
    <div className="relative min-h-screen bg-gray-50">
      {/* Always render children so Next.js doesn't drop the route segment */}
      <div className={status === "authorized" ? "" : "invisible pointer-events-none"}>
        {children}
      </div>

      {status === "checking" && (
        <main className="fixed inset-0 z-50 flex items-center justify-center bg-gray-50 px-4 text-gray-900">
          <p className="text-sm text-gray-600">Checking access...</p>
        </main>
      )}

      {status === "denied" && (
        <main className="fixed inset-0 z-50 flex items-center justify-center bg-gray-50 px-4 text-gray-900">
          <div className="max-w-md rounded-xl border border-gray-300 bg-white p-6 text-sm shadow-sm">
            <h1 className="font-semibold text-gray-900">Admin Access Blocked</h1>
            <p className="mt-2 text-gray-600">{detail}</p>
            <button
              type="button"
              onClick={() => router.replace("/")}
              className="mt-4 rounded-lg bg-gray-900 px-3 py-1.5 text-xs font-medium text-white"
            >
              Back to Portal
            </button>
          </div>
        </main>
      )}
    </div>
  );
}