"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import AdminSubNav from "../../../components/AdminSubNav";
import { createCorrelationId, getApiBaseUrl } from "../../../services/api";

interface ExternalAccountItem {
  userId: string;
  email: string;
  fullName: string | null;
  roleCode: string;
  organizationId: string;
  organizationName: string;
  status: string;
  sponsorUserId: string | null;
  sponsorLabel: string;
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

function endOfDayTomorrowUtcIso(): string {
  const now = new Date();
  return new Date(
    Date.UTC(
      now.getUTCFullYear(),
      now.getUTCMonth(),
      now.getUTCDate() + 1,
      23,
      59,
      59,
      0
    )
  ).toISOString();
}

function sortNewestFirst(items: ExternalAccountItem[]): ExternalAccountItem[] {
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

export default function AdminExternalAccountsPage() {
  const [externalAccounts, setExternalAccounts] = useState<ExternalAccountItem[]>([]);
  const [updatingUserId, setUpdatingUserId] = useState<string | null>(null);
  const [calendarTargetUserId, setCalendarTargetUserId] = useState<string | null>(null);
  const [customExpiryDate, setCustomExpiryDate] = useState<string>("");
  const [feedback, setFeedback] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const [todayStr, setTodayStr] = useState<string>("");

  useEffect(() => {
    setTodayStr(new Date().toISOString().slice(0, 10));
  }, []);

  const loadExternalAccounts = useCallback(async () => {
    try {
      const res = await fetch(`${getApiBaseUrl()}/users/external`, {
        headers: { "X-Correlation-ID": createCorrelationId() },
        credentials: "include",
      });
      if (res.ok) {
        const data = await res.json();
        setExternalAccounts(Array.isArray(data) ? sortNewestFirst(data) : []);
      }
    } catch {
      // Non-blocking
    }
  }, []);

  useEffect(() => {
    void loadExternalAccounts();
  }, [loadExternalAccounts]);

  const sortedAccounts = useMemo(
    () => sortNewestFirst(externalAccounts),
    [externalAccounts]
  );

  function openCalendarPicker(acct: ExternalAccountItem) {
    if (calendarTargetUserId === acct.userId) {
      setCalendarTargetUserId(null);
      return;
    }
    setCalendarTargetUserId(acct.userId);
    setCustomExpiryDate(toDateInputValue(acct.accessExpiresAt));
  }

  function applyQuickDaysPreset(days: number, currentExpiresAt?: string | null) {
    const parsedMs = currentExpiresAt ? Date.parse(currentExpiresAt) : NaN;
    const baseMs = Number.isFinite(parsedMs)
      ? Math.max(Date.now(), parsedMs)
      : Date.now();
    setCustomExpiryDate(
      new Date(baseMs + days * 24 * 60 * 60 * 1000).toISOString().slice(0, 10)
    );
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

  async function handleLifecycleChange(
    userId: string,
    action: "DISABLE" | "EXTEND_CUSTOM" | "ACTIVATE",
    chosenDateStr?: string
  ) {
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
          accessExpiresAt: endOfDayTomorrowLocalIso(),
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

      const res = await fetch(
        `${getApiBaseUrl()}/users/external/${userId}/lifecycle`,
        {
          method: "PATCH",
          headers: {
            "Content-Type": "application/json",
            "X-Correlation-ID": createCorrelationId(),
          },
          credentials: "include",
          body: JSON.stringify(body),
        }
      );

      const payload = await res.json().catch(() => ({}));
      if (!res.ok) {
        throw new Error(
          payload.message || `Failed to update external account (${res.status})`
        );
      }

      if (action === "DISABLE") {
        setFeedback(`Disabled external account ${payload.email} (expiration preserved for audit).`);
      } else if (action === "ACTIVATE") {
        setFeedback(`Activated external account ${payload.email} with expiration set to end-of-day tomorrow.`);
      } else {
        setFeedback(`Updated access expiration to ${chosenDateStr} for ${payload.email}.`);
        setCalendarTargetUserId(null);
      }

      await loadExternalAccounts();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not update external account.");
    } finally {
      setUpdatingUserId(null);
    }
  }

  return (
    <main className="min-h-screen bg-gray-50 px-4 py-8 lg:px-8">
      <div className="mx-auto max-w-[1440px] rounded-xl border border-gray-300 bg-white p-6 shadow-sm">
        <AdminSubNav />

        {feedback && <p className="mb-4 text-xs font-medium text-green-700">{feedback}</p>}
        {error && <p className="mb-4 text-xs font-medium text-red-600">{error}</p>}

        <div className="rounded-lg border border-gray-300">
          <table className="w-full table-fixed divide-y divide-gray-200 text-left text-xs">
            <thead>
              <tr className="bg-gray-50 text-[11px] uppercase text-gray-500">
                <th className="w-[27%] py-2.5 px-3">Account</th>
                <th className="w-[20%] py-2.5 px-3">Organization &amp; Role</th>
                <th className="w-[22%] py-2.5 px-3">Internal Sponsor</th>
                <th className="w-[11%] py-2.5 px-3">Expires</th>
                <th className="w-[10%] py-2.5 px-3">Status</th>
                <th className="w-[10%] py-2.5 px-3 text-right">Actions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-300">
              {sortedAccounts.length === 0 ? (
                <tr>
                  <td colSpan={6} className="py-6 text-center text-gray-500">
                    No external accounts found.
                  </td>
                </tr>
              ) : (
                sortedAccounts.map((acct) => {
                  const isActive = acct.status === "ACTIVE";
                  const isPickerOpen = calendarTargetUserId === acct.userId;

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
                            <div className="font-medium text-gray-900 break-all">
                              {acct.email}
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
                        {acct.sponsorLabel}
                      </td>

                      <td className="py-2.5 px-3 text-gray-600 whitespace-nowrap">
                        {acct.accessExpiresAt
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
                            <button
                              type="button"
                              disabled={updatingUserId === acct.userId}
                              onClick={() => openCalendarPicker(acct)}
                              className="whitespace-nowrap rounded border border-blue-200 bg-blue-50 px-2 py-1 text-[11px] font-medium text-blue-700 hover:bg-blue-100 disabled:opacity-50"
                            >
                              {isPickerOpen ? "Close Calendar" : "Extend Access"}
                            </button>
                            <button
                              type="button"
                              disabled={updatingUserId === acct.userId}
                              onClick={() =>
                                void handleLifecycleChange(acct.userId, "DISABLE")
                              }
                              className="whitespace-nowrap rounded border border-red-200 bg-red-50 px-2 py-1 text-[11px] font-medium text-red-700 hover:bg-red-100 disabled:opacity-50"
                            >
                              Disable
                            </button>
                          </div>
                        ) : (
                          <button
                            type="button"
                            disabled={updatingUserId === acct.userId}
                            onClick={() =>
                              void handleLifecycleChange(acct.userId, "ACTIVATE")
                            }
                            className="whitespace-nowrap rounded border border-green-200 bg-green-50 px-2 py-1 text-[11px] font-medium text-green-700 hover:bg-green-100 disabled:opacity-50"
                          >
                            Activate
                          </button>
                        )}

                        {isActive && isPickerOpen && (
                          <div className="relative z-10 mt-2 w-35 rounded-lg border border-blue-200 bg-blue-50/70 p-2.5 text-left shadow-sm space-y-2">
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
                                    acct.userId,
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