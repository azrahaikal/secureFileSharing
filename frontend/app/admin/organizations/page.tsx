"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import AdminSubNav from "../../../components/AdminSubNav";
import { createCorrelationId, getApiBaseUrl } from "../../../services/api";

interface OrganizationItem {
  id: string;
  name: string;
  type: "INTERNAL" | "CUSTOMER" | "VENDOR" | string;
  status: string;
  createdAt?: string;
}

export default function AdminOrganizationsPage() {
  const [organizations, setOrganizations] = useState<OrganizationItem[]>([]);
  const [typeFilter, setTypeFilter] = useState<string>("ALL");
  const [search, setSearch] = useState("");
  const [loading, setLoading] = useState(true);

  const loadOrganizations = useCallback(async () => {
    setLoading(true);
    try {
      const res = await fetch(`${getApiBaseUrl()}/organizations`, {
        headers: { "X-Correlation-ID": createCorrelationId() },
        credentials: "include",
      });
      if (res.ok) {
        const data = await res.json();
        setOrganizations(Array.isArray(data) ? data : []);
      }
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadOrganizations();
  }, [loadOrganizations]);

  const filteredOrgs = useMemo(() => {
    const q = search.trim().toLowerCase();
    return organizations.filter((org) => {
      const matchesType = typeFilter === "ALL" || org.type === typeFilter;
      const matchesQuery =
        !q ||
        org.name.toLowerCase().includes(q) ||
        org.type.toLowerCase().includes(q) ||
        org.status.toLowerCase().includes(q);
      return matchesType && matchesQuery;
    });
  }, [organizations, typeFilter, search]);

  return (
    <main className="min-h-screen bg-gray-50 px-4 py-8 lg:px-8">
      <div className="mx-auto max-w-[1440px] rounded-xl border border-gray-300 bg-white p-6 shadow-sm">
        <AdminSubNav />

        <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-2 border-gray-300">
            {["ALL", "INTERNAL", "CUSTOMER", "VENDOR"].map((t) => (
              <button
                key={t}
                type="button"
                onClick={() => setTypeFilter(t)}
                className={`rounded-lg px-3 py-1.5 text-xs font-medium ${
                  typeFilter === t
                    ? "bg-gray-900 text-white"
                    : "border border-gray-300 bg-white text-gray-700 hover:bg-gray-200"
                }`}
              >
                {t}
              </button>
            ))}
          </div>

          <input
            type="text"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="Search organization..."
            className="w-full sm:w-64 rounded-lg border border-gray-400 px-3 py-1.5 text-xs text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
          />
        </div>

        <div className="overflow-hidden rounded-lg border border-gray-300">
          <table className="w-full table-fixed divide-y divide-gray-200 text-left text-xs">
            <thead>
              <tr className="bg-gray-50 text-[11px] uppercase text-gray-500">
                <th className="w-[45%] py-2.5 px-4">Organization Name</th>
                <th className="w-[20%] py-2.5 px-4">Type</th>
                <th className="w-[15%] py-2.5 px-4">Status</th>
                <th className="w-[20%] py-2.5 px-4">Created</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-200">
              {loading ? (
                <tr>
                  <td colSpan={4} className="py-6 text-center text-gray-500">
                    Loading organizations...
                  </td>
                </tr>
              ) : filteredOrgs.length === 0 ? (
                <tr>
                  <td colSpan={4} className="py-6 text-center text-gray-500">
                    No matching organizations.
                  </td>
                </tr>
              ) : (
                filteredOrgs.map((org) => (
                  <tr key={org.id}>
                    <td className="py-2.5 px-4 font-medium text-gray-900 break-words">
                      {org.name}
                    </td>
                    <td className="py-2.5 px-4 text-gray-700">{org.type}</td>
                    <td className="py-2.5 px-4">
                      <span
                        className={`rounded-full px-2 py-0.5 text-[11px] font-medium ${
                          org.status === "ACTIVE"
                            ? "bg-green-50 text-green-700"
                            : "bg-gray-100 text-gray-700"
                        }`}
                      >
                        {org.status}
                      </span>
                    </td>
                    <td className="py-2.5 px-4 text-gray-500">
                      {org.createdAt
                        ? new Date(org.createdAt).toLocaleDateString()
                        : "—"}
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </div>
    </main>
  );
}