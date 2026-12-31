"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import AdminSubNav from "../../../components/AdminSubNav";
import { createCorrelationId, getApiBaseUrl } from "../../../services/api";
import { useCurrentUser } from "../../../hooks/useCurrentUser";

type AccountScopeFilter = "ALL" | "INTERNAL" | "EXTERNAL";

interface AccountItem {
  userId: string;
  email: string;
  fullName: string | null;
  accountType?: "INTERNAL" | "EXTERNAL" | string;
  roleCode: string;
  organizationId: string;
  organizationName: string;
  status: string;
  sponsorUserId: string | null;
  sponsorLabel?: string | null;
  accessExpiresAt: string | null;
  reviewDueAt: string | null;
  createdAt?: string | null;
}

function toDateInputValue(isoString?: string | null): string {
  const baseMs = isoString ? Date.parse(isoString) : NaN;
  const startMs = Number.isFinite(baseMs)
    ? Math.max(Date.now(), baseMs)
    : Date.now();
  return new Date(startMs + 30 * 24 * 60 * 60 * 1000).toISOString().slice(0, 10);
}

function isExternalAccount(acct: AccountItem): boolean {
  if (acct.accountType === "INTERNAL") return false;
  if (acct.accountType === "EXTERNAL") return true;
  return Boolean(acct.sponsorUserId || acct.accessExpiresAt || acct.reviewDueAt);
}

function sortNewestFirst(items: AccountItem[]): AccountItem[] {
  return [...items].sort((a, b) => {
    const aCreated = a.createdAt ? Date.parse(a.createdAt) : NaN;
    const bCreated = b.createdAt ? Date.parse(b.createdAt) : NaN;

    if (Number.isFinite(aCreated) && Number.isFinite(bCreated) && bCreated !== aCreated) {
      return bCreated - aCreated;
    }

    const aExp = a.accessExpiresAt ? Date.parse(a.accessExpiresAt) : NaN;
    const bExp = b.accessExpiresAt ? Date.parse(b.accessExpiresAt) : NaN;

    if (Number.isFinite(aExp) && Number.isFinite(bExp) && bExp !== aExp) {
      return bExp - aExp;
    }
    if (Number.isFinite(bExp) && !Number.isFinite(aExp)) return 1;
    if (Number.isFinite(aExp) && !Number.isFinite(bExp)) return -1;

    return b.userId.localeCompare(a.userId);
  });
}

function localEndOfDayToIso(dateStr: string): string {
  const [yearStr, monthStr, dayStr] = dateStr.split("-");
  const year = Number(yearStr);
  const month = Number(monthStr);
  const day = Number(dayStr);

  if (!year || !month || !day) {
    return new Date(`${dateStr}T23:59:59.999`).toISOString();
  }

  return new Date(year, month - 1, day, 23, 59, 59, 999).toISOString();
}

function endOfDayTomorrowLocalIso(): string {
  const now = new Date();
  return new Date(
    now.getFullYear(),
    now.getMonth(),
    now.getDate() + 1,
    23,
    59,
    59,
    999
  ).toISOString();
}

export default function AdminRegisteredAccountsPage() {
  const { user: currentUser } = useCurrentUser();
  const [accounts, setAccounts] = useState<AccountItem[]>([]);
  const [scopeFilter, setScopeFilter] = useState<AccountScopeFilter>("ALL");
  const [searchQuery, setSearchQuery] = useState<string>("");
  const [updatingUserId, setUpdatingUserId] = useState<string | null>(null);
  const [calendarTargetUserId, setCalendarTargetUserId] = useState<string | null>(null);
  const [customExpiryDate, setCustomExpiryDate] = useState<string>("");
  const [feedback, setFeedback] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [todayStr, setTodayStr] = useState<string>("");

  useEffect(() => {
    setTodayStr(new Date().toISOString().slice(0, 10));
  }, []);

  const loadAccounts = useCallback(async () => {
    const headers = { "X-Correlation-ID": createCorrelationId() };
    try {
      const combinedRes = await fetch(
        `${getApiBaseUrl()}/users/accounts?scope=${scopeFilter}`,
        { headers, credentials: "include" }
      );

      if (combinedRes.ok) {
        const data = await combinedRes.json();
        setAccounts(Array.isArray(data) ? sortNewestFirst(data) : []);
        return;
      }

      // Fallback until the combined /users/accounts endpoint exists on the backend
      const fallbackRes = await fetch(`${getApiBaseUrl()}/users/external`, {
        headers,
        credentials: "include",
      });
      if (fallbackRes.ok) {
        const data = await fallbackRes.json();
        const normalized: AccountItem[] = Array.isArray(data)
          ? data.map((item: AccountItem) => ({ ...item, accountType: "EXTERNAL" }))
          : [];
        setAccounts(sortNewestFirst(normalized));
      }
    } catch {
      // Non-blocking
    }
  }, [scopeFilter]);

  useEffect(() => {
    void loadAccounts();
  }, [loadAccounts]);

  const isSuperAdmin = Boolean(currentUser?.roles?.includes("SUPER_ADMIN"));

  const filteredAccounts = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return sortNewestFirst(accounts).filter((acct) => {
      const external = isExternalAccount(acct);
      if (scopeFilter === "EXTERNAL" && !external) return false;
      if (scopeFilter === "INTERNAL" && external) return false;

      if (!q) return true;
      return (
        acct.email.toLowerCase().includes(q) ||
        (acct.fullName ?? "").toLowerCase().includes(q) ||
        acct.organizationName.toLowerCase().includes(q) ||
        acct.roleCode.toLowerCase().includes(q)
      );
    });
  }, [accounts, scopeFilter, searchQuery]);

  function openCalendarPicker(acct: AccountItem) {
    if (calendarTargetUserId === acct.userId) {
      setCalendarTargetUserId(null);
      return;
    }
    setCalendarTargetUserId(acct.userId);
    setCustomExpiryDate(toDateInputValue(acct.accessExpiresAt));
  }

  async function handleLifecycleChange(
    acct: AccountItem,
    action: "DISABLE" | "EXTEND_CUSTOM" | "ACTIVATE",
    chosenDateStr?: string
  ) {
    const userId = acct.userId;
    const external = isExternalAccount(acct);
    setUpdatingUserId(userId);
    setFeedback(null);
    setError(null);

    try {
      let body: Record<string, unknown>;
      if (action === "DISABLE") {
        body = { status: "DISABLED" };
      } else if (action === "ACTIVATE") {
        body = {
          status: "ACTIVE",
          ...(external ? { accessExpiresAt: endOfDayTomorrowLocalIso() } : {}),
        };
      } else {
        if (!chosenDateStr) {
          throw new Error("Please select an expiration date from the calendar.");
        }
        body = {
          status: "ACTIVE",
          accessExpiresAt: localEndOfDayToIso(chosenDateStr),
        };
      }

      const endpoint = external
        ? `${getApiBaseUrl()}/users/external/${userId}/lifecycle`
        : `${getApiBaseUrl()}/users/internal/${userId}/lifecycle`;

      const res = await fetch(endpoint, {
        method: "PATCH",
        headers: {
          "Content-Type": "application/json",
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
        body: JSON.stringify(body),
      });

      const payload = await res.json().catch(() => ({}));
      if (!res.ok) {
        throw new Error(
          payload.message || `Failed to update account (${res.status})`
        );
      }

      if (action === "DISABLE") {
        setFeedback(`Disabled account ${payload.email ?? acct.email}.`);
      } else if (action === "ACTIVATE") {
        setFeedback(`Activated account ${payload.email ?? acct.email}.`);
      } else {
        setFeedback(
          `Updated access expiration to ${chosenDateStr} for ${payload.email ?? acct.email}.`
        );
        setCalendarTargetUserId(null);
      }

      await loadAccounts();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not update account.");
    } finally {
      setUpdatingUserId(null);
    }
  }

  return (
    <main className="min-h-screen bg-gray-50 px-4 py-8 lg:px-8">
      <div className="mx-auto max-w-[1440px] rounded-xl border border-gray-300 bg-white p-6 shadow-sm">
        <AdminSubNav />

        <div className="mb-4 flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="inline-flex rounded-lg border border-gray-300 bg-gray-50 p-1 text-xs">
            {(["ALL", "INTERNAL", "EXTERNAL"] as const).map((scope) => (
              <button
                key={scope}
                type="button"
                onClick={() => setScopeFilter(scope)}
                className={`rounded-md px-3 py-1 font-medium transition-colors ${
                  scopeFilter === scope
                    ? "bg-gray-900 text-white"
                    : "text-gray-700 hover:bg-white"
                }`}
              >
                {scope === "ALL"
                  ? "All Accounts"
                  : scope === "INTERNAL"
                    ? "Internal"
                    : "External"}
              </button>
            ))}
          </div>

          <input
            type="text"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Search email, name, org, or role..."
            className="w-full rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs text-gray-900 placeholder:text-gray-500 focus:border-blue-600 focus:outline-none sm:w-72"
          />
        </div>

        {feedback && <p className="mb-4 text-xs font-medium text-green-700">{feedback}</p>}
        {error && <p className="mb-4 text-xs font-medium text-red-600">{error}</p>}

        <div className="rounded-lg border border-gray-300">
          <table className="w-full table-fixed divide-y divide-gray-200 text-left text-xs">
            <thead>
              <tr className="bg-gray-50 text-[11px] uppercase text-gray-500">
                <th className="w-[26%] py-2.5 px-3">Account</th>
                <th className="w-[21%] py-2.5 px-3">Organization &amp; Role</th>
                <th className="w-[21%] py-2.5 px-3">Internal Sponsor</th>
                <th className="w-[11%] py-2.5 px-3">Expires</th>
                <th className="w-[10%] py-2.5 px-3">Status</th>
                <th className="w-[11%] py-2.5 px-3 text-right">Actions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-300">
              {filteredAccounts.length === 0 ? (
                <tr>
                  <td colSpan={6} className="py-6 text-center text-gray-500">
                    No registered accounts match the current filter.
                  </td>
                </tr>
              ) : (
                filteredAccounts.map((acct) => {
                  const external = isExternalAccount(acct);
                  const isActive = acct.status === "ACTIVE";
                  const isPickerOpen = calendarTargetUserId === acct.userId;
                  const isSelf = currentUser?.userId === acct.userId;
                  const targetIsAdmin =
                    acct.roleCode === "INTERNAL_ADMIN" ||
                    acct.roleCode === "SUPER_ADMIN";
                  const canDisable = !isSelf && (!targetIsAdmin || isSuperAdmin);

                  return (
                    <tr key={acct.userId} className="align-top">
                      <td className="py-2.5 px-3 break-words">
                        <div className="flex items-start gap-2">
                          <span
                            aria-hidden="true"
                            className={`mt-1 h-2 w-2 shrink-0 rounded-full ${
                              isActive ? "bg-green-500" : "bg-red-500"
                            }`}
                          />
                          <div className="min-w-0">
                            <div className="flex flex-wrap items-center gap-1.5">
                              <span className="font-medium text-gray-900 break-all">
                                {acct.email}
                              </span>
                              {scopeFilter === "ALL" && (
                                <span
                                  className={`rounded px-1.5 py-0.5 text-[10px] font-medium ${
                                    external
                                      ? "bg-amber-50 text-amber-800"
                                      : "bg-slate-100 text-slate-700"
                                  }`}
                                >
                                  {external ? "EXTERNAL" : "INTERNAL"}
                                </span>
                              )}
                            </div>
                            {acct.fullName && (
                              <div className="text-[11px] text-gray-500 break-words">
                                {acct.fullName}
                              </div>
                            )}
                          </div>
                        </div>
                      </td>

                      <td className="py-2.5 px-3 break-words">
                        <div className="font-medium text-gray-800">{acct.organizationName}</div>
                        <div className="text-[11px] font-mono text-gray-500">{acct.roleCode}</div>
                      </td>

                      <td className="py-2.5 px-3 text-gray-700 break-words">
                        {external ? acct.sponsorLabel || "—" : "—"}
                      </td>

                      <td className="py-2.5 px-3 text-gray-600 whitespace-nowrap">
                        {external && acct.accessExpiresAt
                          ? new Date(acct.accessExpiresAt).toLocaleDateString()
                          : "—"}
                      </td>

                      <td className="py-2.5 px-3 whitespace-nowrap">
                        <span
                          className={`inline-block rounded-full px-2 py-0.5 text-[11px] font-medium ${
                            isActive
                              ? "bg-green-50 text-green-700"
                              : "bg-red-50 text-red-700"
                          }`}
                        >
                          {acct.status}
                        </span>
                      </td>

                      <td className="py-2.5 px-3 text-right">
                        {isActive ? (
                          <div className="flex flex-col items-end gap-1">
                            {external && (
                              <button
                                type="button"
                                disabled={updatingUserId === acct.userId}
                                onClick={() => openCalendarPicker(acct)}
                                className="whitespace-nowrap rounded border border-blue-200 bg-blue-50 px-2 py-1 text-[11px] font-medium text-blue-700 hover:bg-blue-100 disabled:opacity-50"
                              >
                                {isPickerOpen ? "Close Calendar" : "Extend Access"}
                              </button>
                            )}
                            <button
                              type="button"
                              disabled={updatingUserId === acct.userId || !canDisable}
                              title={
                                isSelf
                                  ? "You cannot disable your own account."
                                  : targetIsAdmin && !isSuperAdmin
                                    ? "Only SUPER_ADMIN can disable an admin account."
                                    : undefined
                              }
                              onClick={() => void handleLifecycleChange(acct, "DISABLE")}
                              className="whitespace-nowrap rounded border border-red-200 bg-red-50 px-2 py-1 text-[11px] font-medium text-red-700 hover:bg-red-100 disabled:opacity-50"
                            >
                              Disable
                            </button>
                          </div>
                        ) : (
                          <button
                            type="button"
                            disabled={updatingUserId === acct.userId}
                            onClick={() => void handleLifecycleChange(acct, "ACTIVATE")}
                            className="whitespace-nowrap rounded border border-green-200 bg-green-50 px-2 py-1 text-[11px] font-medium text-green-700 hover:bg-green-100 disabled:opacity-50"
                          >
                            Activate
                          </button>
                        )}

                        {external && isActive && isPickerOpen && (
                          <div className="relative z-10 mt-2 w-48 rounded-lg border border-blue-200 bg-blue-50/70 p-2.5 text-left shadow-sm space-y-2">
                            <label className="block text-[11px] font-medium text-gray-700">
                              New Expiration Date
                            </label>
                            <input
                              type="date"
                              min={todayStr || undefined}
                              value={customExpiryDate}
                              onChange={(e) => setCustomExpiryDate(e.target.value)}
                              className="block w-full rounded border border-gray-300 bg-white px-2 py-1 text-xs text-gray-900"
                            />
                            <div className="flex justify-end gap-1.5 pt-1">
                              <button
                                type="button"
                                onClick={() => setCalendarTargetUserId(null)}
                                className="rounded px-2 py-1 text-[11px] text-gray-600 hover:bg-gray-200/60"
                              >
                                Cancel
                              </button>
                              <button
                                type="button"
                                disabled={
                                  updatingUserId === acct.userId || !customExpiryDate
                                }
                                onClick={() =>
                                  void handleLifecycleChange(
                                    acct,
                                    "EXTEND_CUSTOM",
                                    customExpiryDate
                                  )
                                }
                                className="rounded bg-blue-600 px-2.5 py-1 text-[11px] font-medium text-white hover:bg-blue-700 disabled:opacity-50"
                              >
                                Save Date
                              </button>
                            </div>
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
      </div>
    </main>
  );
}