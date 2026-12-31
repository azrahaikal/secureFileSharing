"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { createCorrelationId, getApiBaseUrl } from "../services/api";

export default function AdminSubNav() {
  const pathname = usePathname();
  const [roles, setRoles] = useState<string[]>([]);

  useEffect(() => {
    let active = true;
    fetch(`${getApiBaseUrl()}/auth/me`, {
      headers: { "X-Correlation-ID": createCorrelationId() },
      credentials: "include",
    })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (active && Array.isArray(data?.roles)) {
          setRoles(data.roles.map((r: unknown) => String(r).trim().toUpperCase()));
        }
      })
      .catch(() => {
        // Non-blocking
      });
    return () => {
      active = false;
    };
  }, []);

  const isSuperAdmin = roles.includes("SUPER_ADMIN");
  const isInternalAdmin = roles.includes("INTERNAL_ADMIN");
  const canManageAdmin = isSuperAdmin || isInternalAdmin;

  const tabs = [
    ...(canManageAdmin
      ? [
          {
            href: "/admin/onboarding",
            label: "Register Org & Invite User",
          },
          {
            href: "/admin/organizations",
            label: "Registered Organizations",
          },
          {
            href: "/admin/accounts",
            label: "Registered Accounts",
          },
        ]
      : []),
    ...(isSuperAdmin
      ? [
          {
            href: "/admin/audit-logs",
            label: "Activity Logs",
          },
          {
            href: "/admin/tenants",
            label: "Tenants",
          },
          {
            href: "/admin/approvals",
            label: "Approvals",
          },
        ]
      : []),
    // {
    //   href: "/admin/approvals",
    //   label: "Approvals",
    // },
  ];

  return (
    <div className="mb-6 flex flex-wrap items-center justify-between gap-3 border-b border-gray-200 pb-4">
      <div className="flex flex-wrap items-center gap-2">
        <Link
          href="/"
          className="rounded-lg border border-indigo-300 bg-indigo-50 px-3 py-1.5 text-xs font-medium text-indigo-700 hover:bg-indigo-200"
        >
          ← Back to Portal
        </Link>

        {tabs.map((tab) => {
          const isActive = pathname === tab.href || pathname.startsWith(`${tab.href}/`);
          return (
            <Link
              key={tab.href}
              href={tab.href}
              className={`rounded-lg px-3 py-1.5 text-xs font-medium transition-colors ${
                isActive
                  ? "bg-gray-900 text-white"
                  : "border border-gray-300 bg-white text-gray-700 hover:bg-gray-200"
              }`}
            >
              {tab.label}
            </Link>
          );
        })}
      </div>
    </div>
  );
}