"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";

const ADMIN_TABS = [
  { href: "/admin/onboarding", label: "Register Org & Invite User" },
  { href: "/admin/organizations", label: "Registered Organizations" },
  { href: "/admin/external-accounts", label: "External Accounts" },
];

export default function AdminSubNav() {
  const pathname = usePathname();

  return (
    <div className="mb-6 flex flex-wrap items-center justify-between gap-3 border-b border-gray-300 pb-4">
      <div>
        <h1 className="text-lg font-semibold text-gray-900">
          Internal Admin Governance Workspace
        </h1>
        <p className="text-xs text-gray-500">
          Section 13.1 lifecycle management, organizations, and onboarding.
        </p>
      </div>

    <nav className="flex flex-wrap items-center gap-2" aria-label="Admin sections">
        <Link
          href="/"
          className="rounded-lg border border-gray-300 bg-gray-50 px-3.5 py-2 text-xs font-medium text-gray-700 hover:bg-gray-100"
        >
          ← Back to Portal
        </Link>
        {ADMIN_TABS.map((tab) => {
          const active = pathname === tab.href;
          return (
            <Link
              key={tab.href}
              href={tab.href}
              className={`rounded-lg px-3.5 py-2 text-xs font-medium transition ${
                active
                  ? "bg-indigo-600 text-white"
                  : "border border-gray-200 bg-white text-gray-700 hover:bg-gray-50"
              }`}
            >
              {tab.label}
            </Link>
          );
        })}
      </nav>

    </div>
  );
}