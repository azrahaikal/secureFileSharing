"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import AdminSubNav from "../../../components/AdminSubNav";
import { formatBytes, normalizeRoles, type TenantQuotaItem } from "@/services/adminAccess";
import { createCorrelationId, getApiBaseUrl } from "../../../services/api";

const BYTES_PER_GB = 1024 * 1024 * 1024;

export default function AdminTenantsPage() {
  const [authChecked, setAuthChecked] = useState(false);
  const [isSuperAdmin, setIsSuperAdmin] = useState(false);

  const [tenants, setTenants] = useState<TenantQuotaItem[]>([]);
  const [quotaInputsGb, setQuotaInputsGb] = useState<Record<string, string>>({});
  const [search, setSearch] = useState("");
  const [loading, setLoading] = useState(false);
  const [savingId, setSavingId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [banner, setBanner] = useState<string | null>(null);

  const loadTenants = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await fetch(`${getApiBaseUrl()}/tenants`, {
        credentials: "include",
        headers: { "X-Correlation-ID": createCorrelationId() },
      });

      if (res.status === 403) {
        setIsSuperAdmin(false);
        setError("Access denied: SUPER_ADMIN role is required to view /admin/tenants.");
        return;
      }
      if (!res.ok) {
        const body = await res.json().catch(() => ({}));
        throw new Error(body.message || `Failed to load tenants (${res.status})`);
      }

      const data: TenantQuotaItem[] = await res.json();
      setTenants(data);

      const nextInputs: Record<string, string> = {};
      for (const item of data) {
        nextInputs[item.organizationId] =
          item.storageQuotaBytes === null
            ? ""
            : (item.storageQuotaBytes / BYTES_PER_GB).toFixed(2);
      }
      setQuotaInputsGb(nextInputs);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to load tenants.");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    let active = true;
    fetch(`${getApiBaseUrl()}/auth/me`, {
      credentials: "include",
      headers: { "X-Correlation-ID": createCorrelationId() },
    })
      .then((res) => (res.ok ? res.json() : null))
      .then((me) => {
        if (!active) return;
        const roles = normalizeRoles(me?.roles);
        const allowed = roles.includes("SUPER_ADMIN");
        setIsSuperAdmin(allowed);
        setAuthChecked(true);
        if (allowed) {
          void loadTenants();
        }
      })
      .catch(() => {
        if (!active) return;
        setIsSuperAdmin(false);
        setAuthChecked(true);
      });

    return () => {
      active = false;
    };
  }, [loadTenants]);

  const filteredTenants = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return tenants;
    return tenants.filter(
      (t) =>
        t.name.toLowerCase().includes(q) ||
        t.status.toLowerCase().includes(q) ||
        t.organizationId.toLowerCase().includes(q)
    );
  }, [tenants, search]);

  const totals = useMemo(() => {
    const used = tenants.reduce((acc, t) => acc + (t.storageUsedBytes || 0), 0);
    const hasUnlimited = tenants.some((t) => t.storageQuotaBytes === null);
    const quota = tenants.reduce((acc, t) => acc + (t.storageQuotaBytes ?? 0), 0);
    const blockedCount = tenants.filter(
      (t) => t.storageQuotaBytes !== null && t.storageUsedBytes >= t.storageQuotaBytes
    ).length;
    return { used, quota, hasUnlimited, blockedCount };
  }, [tenants]);

  async function handleSaveQuota(orgId: string) {
    setSavingId(orgId);
    setError(null);
    setBanner(null);

    const raw = (quotaInputsGb[orgId] ?? "").trim();
    let quotaBytes: number | null = null;

    if (raw !== "") {
      const parsedGb = Number(raw);
      if (!Number.isFinite(parsedGb) || parsedGb < 0) {
        setError("Quota must be a non-negative number in GB, or blank for unlimited.");
        setSavingId(null);
        return;
      }
      quotaBytes = Math.round(parsedGb * BYTES_PER_GB);
    }

    try {
      const res = await fetch(`${getApiBaseUrl()}/tenants/${orgId}/quota`, {
        method: "PATCH",
        credentials: "include",
        headers: {
          "Content-Type": "application/json",
          "X-Correlation-ID": createCorrelationId(),
        },
        body: JSON.stringify({ storageQuotaBytes: quotaBytes }),
      });

      const body = await res.json().catch(() => ({}));
      if (!res.ok) {
        throw new Error(body.message || `Failed to update quota (${res.status})`);
      }

      setBanner(
        `Updated storage quota for ${body.name ?? orgId} (${
          quotaBytes === null ? "0" : formatBytes(quotaBytes)
        }).`
      );
      await loadTenants();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to update quota.");
    } finally {
      setSavingId(null);
    }
  }

  return (
    <main className="min-h-screen bg-gray-50 px-4 py-8 text-gray-900 lg:px-8">
      <div className="mx-auto max-w-[1440px] rounded-xl border border-gray-200 bg-white p-6 shadow-sm">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
          <div>
            <h1 className="text-2xl font-semibold tracking-tight">Tenant Storage Quotas</h1>
            <p className="text-sm text-gray-600">
              Manage per-unit storage caps. Uploads exceeding a unit&apos;s quota are hard-blocked.
            </p>
          </div>
        </div>

        <AdminSubNav />

        {!authChecked ? (
          <p className="text-sm text-gray-500">Checking permissions...</p>
        ) : !isSuperAdmin ? (
          <div className="rounded-lg border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800">
            {error || "Access denied: only SUPER_ADMIN can access /admin/tenants."}
          </div>
        ) : (
          <>
            {banner && (
              <div className="mb-4 rounded-lg border border-emerald-200 bg-emerald-50 px-4 py-3 text-sm text-emerald-800">
                {banner}
              </div>
            )}
            {error && (
              <div className="mb-4 rounded-lg border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-800">
                {error}
              </div>
            )}

            <div className="mb-5 grid grid-cols-1 gap-4 sm:grid-cols-4">
              <div className="rounded-lg border border-gray-200 p-4">
                <div className="text-xs font-medium text-gray-500">Units Tracked</div>
                <div className="mt-1 text-xl font-semibold">{tenants.length}</div>
              </div>
              <div className="rounded-lg border border-gray-200 p-4">
                <div className="text-xs font-medium text-gray-500">Total Used</div>
                <div className="mt-1 text-xl font-semibold">{formatBytes(totals.used)}</div>
              </div>
              <div className="rounded-lg border border-gray-200 p-4">
                <div className="text-xs font-medium text-gray-500">Allocated Quota</div>
                <div className="mt-1 text-xl font-semibold">
                  {formatBytes(totals.quota)}
                </div>
              </div>
              <div className="rounded-lg border border-gray-200 p-4">
                <div className="text-xs font-medium text-gray-500">Hard-Blocked Units</div>
                <div className="mt-1 text-xl font-semibold text-rose-700">{totals.blockedCount}</div>
              </div>
            </div>

            <div className="mb-4 flex items-center justify-between gap-3">
              <input
                type="text"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                placeholder="Search unit name or status..."
                className="w-full max-w-sm rounded-lg border border-gray-300 px-3 py-2 text-sm focus:border-gray-900 focus:outline-none"
              />

              {isSuperAdmin && (
                <button
                  type="button"
                  onClick={() => void loadTenants()}
                  disabled={loading}
                  className="rounded-lg border border-gray-300 bg-white px-3.5 py-2 text-sm font-medium text-gray-800 hover:bg-gray-200 disabled:opacity-50"
                >
                  {loading ? "Refreshing..." : "Refresh"}
                </button>
              )}
            </div>

            <div className="overflow-x-auto rounded-lg border border-gray-200">
              <table className="min-w-full divide-y divide-gray-200 text-sm">
                <thead className="bg-gray-50 text-left text-xs font-semibold uppercase tracking-wider text-gray-500">
                  <tr>
                    <th className="px-4 py-3">Unit</th>
                    {/* <th className="px-4 py-3">Status</th> */}
                    <th className="px-4 py-3">Used</th>
                    <th className="px-4 py-3">Utilization</th>
                    <th className="px-4 py-3">Quota (GB)</th>
                    <th className="px-4 py-3 text-right">Action</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-gray-200 bg-white">
                  {filteredTenants.map((unit) => {
                    const hasQuota = unit.storageQuotaBytes !== null && unit.storageQuotaBytes > 0;
                    const pct = hasQuota
                      ? Math.min(100, (unit.storageUsedBytes / unit.storageQuotaBytes!) * 100)
                      : 0;
                    const isBlocked =
                      (unit.storageQuotaBytes !== null && unit.storageUsedBytes >= unit.storageQuotaBytes)
                      || (unit.storageQuotaBytes === 0);

                    return (
                      <tr key={unit.organizationId}>
                        <td className="px-4 py-3 font-medium text-gray-900">{unit.name}</td>
                        {/* <td className="px-4 py-3">
                          <span
                            className={`inline-flex rounded-full px-2.5 py-0.5 text-xs font-medium ${
                              isBlocked
                                ? "bg-rose-100 text-rose-800"
                                : "bg-emerald-100 text-emerald-800"
                            }`}
                          >
                            {isBlocked ? "INACTIVE" : unit.status}
                          </span>
                        </td> */}
                        <td className="px-4 py-3 tabular-nums">
                        {unit.storageQuotaBytes == null || unit.storageQuotaBytes === 0 ? (
                          "N/A"
                        ) : (
                          <>
                            {formatBytes(unit.storageUsedBytes)} / {formatBytes(unit.storageQuotaBytes)}
                          </>
                        )}
                      </td>
                        <td className="px-4 py-3">
                          {unit.storageQuotaBytes === null || unit.storageQuotaBytes === 0 ? (
                            <span className="text-xs text-gray-500">N/A</span>
                          ) : (
                            <div className="flex items-center gap-2">
                              <div className="h-2 w-28 overflow-hidden rounded-full bg-gray-200">
                                <div
                                  className={`h-full ${isBlocked ? "bg-rose-600" : "bg-gray-900"}`}
                                  style={{ width: `${pct}%` }}
                                />
                              </div>
                              <span className="text-xs tabular-nums text-gray-600">
                                {((unit.storageUsedBytes / unit.storageQuotaBytes) * 100).toFixed(1)}%
                              </span>
                            </div>
                          )}
                        </td>
                        <td className="px-4 py-3">
                          <input
                            type="number"
                            step="0.1"
                            min="0"
                            value={quotaInputsGb[unit.organizationId] ?? ""}
                            onChange={(e) =>
                              setQuotaInputsGb((prev) => ({
                                ...prev,
                                [unit.organizationId]: e.target.value,
                              }))
                            }
                            placeholder="50.0"
                            className="w-28 rounded-md border border-gray-300 px-2.5 py-1.5 text-sm tabular-nums"
                          />
                        </td>
                        <td className="px-4 py-3 text-right">
                          <button
                            type="button"
                            onClick={() => void handleSaveQuota(unit.organizationId)}
                            disabled={savingId === unit.organizationId}
                            className="rounded-md bg-gray-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-gray-800 disabled:opacity-50"
                          >
                            {savingId === unit.organizationId ? "Saving..." : "Save Quota"}
                          </button>
                        </td>
                      </tr>
                    );
                  })}
                  {!loading && filteredTenants.length === 0 && (
                    <tr>
                      <td colSpan={6} className="px-4 py-8 text-center text-gray-500">
                        No units match your filter.
                      </td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
          </>
        )}
      </div>
    </main>
  );
}