
"use client";

import { ReactNode, useEffect, useMemo } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { createCorrelationId, getApiBaseUrl } from "../../services/api";
import { useCurrentUser } from "../../hooks/useCurrentUser";

type AccessStatus = "checking" | "authorized" | "denied";

const ALLOWED_ADMIN_ROLES = new Set([
  "INTERNAL_ADMIN",
  "SUPER_ADMIN",
  "APPROVER",
]);

export default function AdminLayout({ children }: { children: ReactNode }) {
  const router = useRouter();
  const { user: currentUser, setUser: setCurrentUser, loading, error, refresh } =
    useCurrentUser();

  const { status, detail } = useMemo<{ status: AccessStatus; detail: string }>(() => {
    if (loading) {
      return { status: "checking", detail: "" };
    }
    if (error) {
      return { status: "denied", detail: error };
    }
    if (!currentUser) {
      return { status: "checking", detail: "" };
    }

    const roles = currentUser.roles ?? [];
    const hasAccess = roles.some((role) => ALLOWED_ADMIN_ROLES.has(role));
    if (!hasAccess) {
      return {
        status: "denied",
        detail: "Your account does not have permission to access admin routes.",
      };
    }

    return { status: "authorized", detail: "" };
  }, [currentUser, error, loading]);

  useEffect(() => {
    if (!loading && !error && !currentUser) {
      router.replace("/login");
    }
  }, [currentUser, error, loading, router]);

  useEffect(() => {
    function handlePageShow(event: PageTransitionEvent) {
      if (event.persisted) {
        void refresh();
      }
    }
    window.addEventListener("pageshow", handlePageShow);
    return () => window.removeEventListener("pageshow", handlePageShow);
  }, [refresh]);

  async function handleLogout() {
    setCurrentUser(null);
    try {
      await fetch(`${getApiBaseUrl()}/auth/logout`, {
        method: "POST",
        headers: {
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
      });
    } finally {
      window.location.replace("/login");
    }
  }

  return (
    <div className="relative min-h-screen bg-gray-50 text-gray-900">
      {status === "authorized" && (
        <header className="sticky top-0 z-30 border-b border-gray-200 bg-white">
          <div className="mx-auto flex max-w-7xl items-center justify-between px-6 py-4">
            <div>
              <h1 className="text-lg font-semibold text-gray-900">
                Secure File Sharing Portal
              </h1>
              <p className="text-xs text-gray-500">
                Project-scoped workspaces and permission-driven document exchange
              </p>
            </div>
            <div className="flex items-center gap-4">
              {/* {currentUser?.roles?.includes("INTERNAL_ADMIN") ||
              currentUser?.roles?.includes("SUPER_ADMIN") ? (
                <Link
                  href="/admin/onboarding"
                  className="rounded-lg border border-indigo-200 bg-indigo-50 px-3 py-1.5 text-sm font-medium text-indigo-700 hover:bg-indigo-100"
                >
                  Admin Console
                </Link>
              ) : currentUser?.roles?.includes("APPROVER") ? (
                <Link
                  href="/admin/approvals"
                  className="rounded-lg border border-blue-200 bg-blue-50 px-3 py-1.5 text-sm font-medium text-blue-700 hover:bg-blue-100"
                >
                  Approvals
                </Link>
              ) : null} */}

              <div className="text-right">
                <p className="text-sm font-medium text-gray-900">
                  {currentUser?.username || "Signed-in User"}
                </p>
                {currentUser?.email && (
                  <p className="text-xs text-gray-500">{currentUser.email}</p>
                )}
              </div>

              <button
                type="button"
                onClick={handleLogout}
                className="rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-sm font-medium text-gray-700 hover:bg-gray-200"
              >
                Sign out
              </button>
            </div>
          </div>
        </header>
      )}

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