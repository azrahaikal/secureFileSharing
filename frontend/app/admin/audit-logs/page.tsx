"use client";

import { useCallback, useEffect, useState } from "react";
import AdminSubNav from "../../../components/AdminSubNav";
import { createCorrelationId, getApiBaseUrl } from "../../../services/api";

interface AuditLogItem {
  id: string;
  occurredAt: string;
  actorId: string | null;
  actorEmail: string;
  rolesSnapshot: string;
  sourceIp: string;
  action: string;
  status: "SUCCESS" | "FAILED" | string;
  targetType?: string | null;
  targetId?: string | null;
  correlationId?: string | null;
  details?: string | null;
}

interface AuditLogPageResponse {
  items: AuditLogItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  actions: string[];
}

function toLocalDatetimeInputValue(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(
    date.getHours()
  )}:${pad(date.getMinutes())}`;
}

function formatDateTimeParts(iso: string): { dateTime: string; zone: string } {
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) {
    return { dateTime: iso, zone: "" };
  }
  const day = String(parsed.getDate()).padStart(2, "0");
  const month = parsed.toLocaleString("en-US", { month: "short" });
  const year = parsed.getFullYear();
  const hours = String(parsed.getHours()).padStart(2, "0");
  const minutes = String(parsed.getMinutes()).padStart(2, "0");
  const seconds = String(parsed.getSeconds()).padStart(2, "0");
  return {
    dateTime: `${day} ${month} ${year} ${hours}:${minutes}:${seconds}`,
    zone: "Local",
  };
}

function buildQueryParams(params: {
  user: string;
  action: string;
  status: string;
  fromLocal: string;
  toLocal: string;
  page?: number;
  size?: number;
  format?: "csv" | "xlsx";
}): URLSearchParams {
  const sp = new URLSearchParams();
  if (params.user.trim()) sp.set("user", params.user.trim());
  if (params.action && params.action !== "ALL") sp.set("action", params.action.trim());
  if (params.status && params.status !== "ALL") sp.set("status", params.status);

  if (params.fromLocal) {
    const fromDate = new Date(params.fromLocal);
    if (!Number.isNaN(fromDate.getTime())) {
      sp.set("from", fromDate.toISOString());
    }
  }
  if (params.toLocal) {
    const toDate = new Date(params.toLocal);
    if (!Number.isNaN(toDate.getTime())) {
      sp.set("to", toDate.toISOString());
    }
  }

  if (typeof params.page === "number") sp.set("page", String(params.page));
  if (typeof params.size === "number") sp.set("size", String(params.size));
  if (params.format) sp.set("format", params.format);
  return sp;
}

export default function AdminActivityLogsPage() {
  const [logs, setLogs] = useState<AuditLogItem[]>([]);
  const [availableActions, setAvailableActions] = useState<string[]>([]);
  const [userFilter, setUserFilter] = useState<string>("");
  const [actionFilter, setActionFilter] = useState<string>("ALL");
  const [statusFilter, setStatusFilter] = useState<string>("ALL");

  const [fromLocal, setFromLocal] = useState<string>("");
  const [toLocal, setToLocal] = useState<string>("");
  const [rangeInitialized, setRangeInitialized] = useState<boolean>(false);

  const [page, setPage] = useState<number>(0);
  const [size] = useState<number>(25);
  const [totalPages, setTotalPages] = useState<number>(0);
  const [totalElements, setTotalElements] = useState<number>(0);

  const [loading, setLoading] = useState<boolean>(false);
  const [exportingFormat, setExportingFormat] = useState<"csv" | "xlsx" | null>(null);
  const [feedback, setFeedback] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const loadLogs = useCallback(
    async (targetPage: number) => {
      setLoading(true);
      setError(null);
      try {
        const sp = buildQueryParams({
          user: userFilter,
          action: actionFilter,
          status: statusFilter,
          fromLocal,
          toLocal,
          page: targetPage,
          size,
        });

        const res = await fetch(`${getApiBaseUrl()}/audit-logs?${sp.toString()}`, {
          headers: { "X-Correlation-ID": createCorrelationId() },
          credentials: "include",
        });

        const payload = await res.json().catch(() => ({}));
        if (!res.ok) {
          throw new Error(payload.message || `Failed to load activity logs (${res.status})`);
        }

        const data = payload as AuditLogPageResponse;
        setLogs(Array.isArray(data.items) ? data.items : []);
        setPage(typeof data.page === "number" ? data.page : 0);
        setTotalPages(typeof data.totalPages === "number" ? data.totalPages : 0);
        setTotalElements(typeof data.totalElements === "number" ? data.totalElements : 0);
        if (Array.isArray(data.actions)) {
          setAvailableActions(data.actions);
        }
      } catch (err) {
        setError(err instanceof Error ? err.message : "Could not load activity logs.");
      } finally {
        setLoading(false);
      }
    },
    [userFilter, actionFilter, statusFilter, fromLocal, toLocal, size]
  );

  useEffect(() => {
  const now = new Date();
  setFromLocal(toLocalDatetimeInputValue(new Date(now.getTime() - 24 * 60 * 60 * 1000)));
  setToLocal(toLocalDatetimeInputValue(now));
  setRangeInitialized(true);
  }, []);

  function handleResetFilters() {
    setUserFilter("");
    setActionFilter("ALL");
    setStatusFilter("ALL");
    const now = new Date();
    setFromLocal(toLocalDatetimeInputValue(new Date(now.getTime() - 24 * 60 * 60 * 1000)));
    setToLocal(toLocalDatetimeInputValue(now));
    setFeedback(null);
    setError(null);
  }

  async function handleExport(format: "csv" | "xlsx") {
    setFeedback(null);
    setError(null);

    if (!fromLocal || !toLocal) {
      setError("Please define both Start Time and End Time before exporting.");
      return;
    }

    const fromMs = Date.parse(fromLocal);
    const toMs = Date.parse(toLocal);
    if (Number.isNaN(fromMs) || Number.isNaN(toMs) || fromMs > toMs) {
      setError("Start Time must be earlier than or equal to End Time.");
      return;
    }

    setExportingFormat(format);
    try {
      const sp = buildQueryParams({
        user: userFilter,
        action: actionFilter,
        status: statusFilter,
        fromLocal,
        toLocal,
        format,
      });

      const res = await fetch(`${getApiBaseUrl()}/audit-logs/export?${sp.toString()}`, {
        headers: { "X-Correlation-ID": createCorrelationId() },
        credentials: "include",
      });

      if (!res.ok) {
        const errPayload = await res.json().catch(() => ({}));
        throw new Error(errPayload.message || `Export failed (${res.status})`);
      }

      const blob = await res.blob();
      const disposition = res.headers.get("Content-Disposition") || "";
      const match = disposition.match(/filename="?([^"]+)"?/i);
      const filename = match?.[1] || `activity-logs.${format}`;

      const url = URL.createObjectURL(blob);
      const anchor = document.createElement("a");
      anchor.href = url;
      anchor.download = filename;
      document.body.appendChild(anchor);
      anchor.click();
      anchor.remove();
      URL.revokeObjectURL(url);

      setFeedback(`Exported ${filename} for the selected time range.`);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not export activity logs.");
    } finally {
      setExportingFormat(null);
    }
  }

  const canExport = Boolean(fromLocal && toLocal);

  return (
    <main className="min-h-screen bg-gray-50 px-4 py-8 lg:px-8">
      <div className="mx-auto max-w-[1440px] rounded-xl border border-gray-300 bg-white p-6 shadow-sm">
        <AdminSubNav />

        <div className="mb-5 flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <h1 className="text-lg font-semibold text-gray-900">Activity Logs</h1>
            <p className="text-xs text-gray-500">
              Audit trail of authentication, governance, and document actions ({totalElements} total).
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              disabled={!canExport || exportingFormat !== null}
              onClick={() => void handleExport("csv")}
              title={
                canExport
                  ? "Export filtered logs as CSV"
                  : "Define both From and To times to export"
              }
              className="rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs font-medium text-gray-800 hover:bg-gray-200 disabled:cursor-not-allowed disabled:opacity-50"
            >
              {exportingFormat === "csv" ? "Exporting CSV..." : "Export CSV"}
            </button>
            <button
              type="button"
              disabled={!canExport || exportingFormat !== null}
              onClick={() => void handleExport("xlsx")}
              title={
                canExport
                  ? "Export filtered logs as Excel (.xlsx)"
                  : "Define both From and To times to export"
              }
              className="rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs font-medium text-gray-800 hover:bg-gray-200 disabled:cursor-not-allowed disabled:opacity-50"
            >
              {exportingFormat === "xlsx" ? "Exporting Excel..." : "Export Excel (.xlsx)"}
            </button>
          </div>
        </div>

        {/* Filters */}
        <div className="mb-5 grid grid-cols-1 gap-3 rounded-lg border border-gray-200 bg-gray-50 p-4 sm:grid-cols-2 lg:grid-cols-5">
          <div>
            <label className="mb-1 block text-[11px] font-medium text-gray-700">User (Email)</label>
            <input
              type="text"
              value={userFilter}
              onChange={(e) => setUserFilter(e.target.value)}
              placeholder="Search email..."
              className="w-full rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs text-gray-900 placeholder:text-gray-500 focus:border-blue-600 focus:outline-none dark:border-neutral-700 dark:bg-neutral-900 dark:text-neutral-100"
            />
          </div>

          <div>
            <label className="mb-1 block text-[11px] font-medium text-gray-700">Action</label>
            <select
              value={actionFilter}
              onChange={(e) => setActionFilter(e.target.value)}
              className="w-full rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs text-gray-900 focus:border-blue-600 focus:outline-none dark:border-neutral-700 dark:bg-neutral-900 dark:text-neutral-100"
            >
              <option value="ALL">All Actions</option>
              {availableActions.map((act) => (
                <option key={act} value={act}>
                  {act}
                </option>
              ))}
            </select>
          </div>

          <div>
            <label className="mb-1 block text-[11px] font-medium text-gray-700">Status</label>
            <select
              value={statusFilter}
              onChange={(e) => setStatusFilter(e.target.value)}
              className="w-full rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs text-gray-900 focus:border-blue-600 focus:outline-none dark:border-neutral-700 dark:bg-neutral-900 dark:text-neutral-100"
            >
              <option value="ALL">All Statuses</option>
              <option value="SUCCESS">Success</option>
              <option value="FAILED">Failed</option>
            </select>
          </div>

          <div>
            <label className="mb-1 block text-[11px] font-medium text-gray-700">
              From (Required for Export)
            </label>
            <input
              type="datetime-local"
              value={fromLocal}
              onChange={(e) => setFromLocal(e.target.value)}
              className="w-full rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs text-gray-900 focus:border-blue-600 focus:outline-none dark:border-neutral-700 dark:bg-neutral-900 dark:text-neutral-100"
            />
          </div>

          <div>
            <label className="mb-1 block text-[11px] font-medium text-gray-700">
              To (Required for Export)
            </label>
            <input
              type="datetime-local"
              value={toLocal}
              onChange={(e) => setToLocal(e.target.value)}
              className="w-full rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs text-gray-900 focus:border-blue-600 focus:outline-none dark:border-neutral-700 dark:bg-neutral-900 dark:text-neutral-100"
            />
          </div>

          <div className="flex items-center justify-between gap-2 sm:col-span-2 lg:col-span-5">
            <span className="text-[11px] text-gray-500">
              {canExport
                ? "Export uses the selected From/To range and active filters (max 90 days)."
                : "Set both From and To timestamps to enable CSV/Excel export."}
            </span>
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={handleResetFilters}
                className="rounded-lg border border-gray-300 bg-white px-3 py-1 text-xs font-medium text-gray-700 hover:bg-gray-200"
              >
                Reset
              </button>
              <button
                type="button"
                onClick={() => void loadLogs(0)}
                className="rounded-lg border border-blue-200 bg-blue-50 px-3 py-1 text-xs font-medium text-blue-700 hover:bg-blue-200"
              >
                Refresh
              </button>
            </div>
          </div>
        </div>

        {feedback && <p className="mb-4 text-xs font-medium text-green-700">{feedback}</p>}
        {error && <p className="mb-4 text-xs font-medium text-red-600">{error}</p>}

        {/* Table */}
        <div className="overflow-x-auto rounded-lg border border-gray-300">
          <table className="w-full min-w-[820px] table-fixed divide-y divide-gray-200 text-left text-xs">
            <thead>
              <tr className="bg-gray-50 text-[11px] uppercase text-gray-500">
                <th className="w-[21%] px-3 py-2.5">Time</th>
                <th className="w-[24%] px-3 py-2.5">User (Email)</th>
                <th className="w-[18%] px-3 py-2.5">Roles</th>
                <th className="w-[13%] px-3 py-2.5">IP Address</th>
                <th className="w-[24%] px-3 py-2.5">Action &amp; Status</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-200">
              {loading ? (
                <tr>
                  <td colSpan={5} className="py-6 text-center text-gray-500">
                    Loading activity logs...
                  </td>
                </tr>
              ) : logs.length === 0 ? (
                <tr>
                  <td colSpan={5} className="py-6 text-center text-gray-500">
                    No activity logs found for the current filters.
                  </td>
                </tr>
              ) : (
                logs.map((row) => {
                  const ts = formatDateTimeParts(row.occurredAt);
                  const isSuccess = row.status === "SUCCESS";
                  return (
                    <tr key={row.id} className="align-top">
                      <td className="px-3 py-2.5 font-mono text-[11px] text-gray-800 whitespace-nowrap">
                        <div>{ts.dateTime}</div>
                        {ts.zone && <div className="text-[10px] text-gray-400">{ts.zone}</div>}
                      </td>
                      <td className="px-3 py-2.5 font-medium text-gray-900 break-all">
                        {row.actorEmail}
                      </td>
                      <td className="px-3 py-2.5 text-gray-700 break-words">
                        {row.rolesSnapshot || "—"}
                      </td>
                      <td className="px-3 py-2.5 font-mono text-[11px] text-gray-600 break-all">
                        {row.sourceIp || "—"}
                      </td>
                      <td className="px-3 py-2.5">
                        <div className="flex flex-wrap items-center gap-2">
                          <span className="font-mono text-[11px] font-medium text-gray-900">
                            {row.action}
                          </span>
                          <span
                            className={`inline-block rounded-full px-2 py-0.5 text-[10px] font-medium ${
                              isSuccess
                                ? "bg-green-50 text-green-700"
                                : "bg-red-50 text-red-700"
                            }`}
                          >
                            {row.status}
                          </span>
                        </div>
                        {row.details && (
                          <div className="mt-1 text-[11px] text-gray-500 break-words">
                            {row.details}
                          </div>
                        )}
                      </td>
                    </tr>
                  );
                })
              )}
            </tbody>
          </table>
        </div>

        {/* Pagination */}
        <div className="mt-4 flex items-center justify-between text-xs text-gray-600">
          <span>
            Page {totalPages === 0 ? 0 : page + 1} of {totalPages}
          </span>
          <div className="flex items-center gap-2">
            <button
              type="button"
              disabled={loading || page <= 0}
              onClick={() => void loadLogs(page - 1)}
              className="rounded-lg border border-gray-300 bg-white px-3 py-1 font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
            >
              Previous
            </button>
            <button
              type="button"
              disabled={loading || page + 1 >= totalPages}
              onClick={() => void loadLogs(page + 1)}
              className="rounded-lg border border-gray-300 bg-white px-3 py-1 font-medium text-gray-700 hover:bg-gray-50 disabled:opacity-50"
            >
              Next
            </button>
          </div>
        </div>
      </div>
    </main>
  );
}