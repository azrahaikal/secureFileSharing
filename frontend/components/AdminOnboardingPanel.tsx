"use client";
import { FormEvent, useCallback, useEffect, useMemo, useState } from "react";
import { createCorrelationId, getApiBaseUrl } from "../services/api";

interface OrganizationItem {
  id: string;
  name: string;
  type: "INTERNAL" | "CUSTOMER" | "VENDOR" | string;
  status: string;
  createdAt?: string;
}

interface InternalSponsorItem {
  id: string;
  fullName: string;
  email: string;
}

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
}

interface InviteResult {
  invitationId: string;
  email: string;
  roleCode: string;
  expiresAt: string;
  inviteToken: string;
  inviteLink: string;
}

type InviteRoleOption = "INTERNAL_USER" | "APPROVER" | "CUSTOMER" | "VENDOR";

function toDateInputValue(isoString?: string | null): string {
  const baseMs = isoString ? Date.parse(isoString) : NaN;
  const startMs = Number.isFinite(baseMs)
    ? Math.max(Date.now(), baseMs)
    : Date.now();
  const suggested = new Date(startMs + 30 * 24 * 60 * 60 * 1000);
  return suggested.toISOString().slice(0, 10);
}

function endOfDayTomorrowUtcIso(): string {
  const now = new Date();
  const endOfTomorrowUtc = new Date(
    Date.UTC(
      now.getUTCFullYear(),
      now.getUTCMonth(),
      now.getUTCDate() + 1,
      23,
      59,
      59,
      0
    )
  );
  return endOfTomorrowUtc.toISOString();
}

export default function AdminOnboardingPanel() {
  const [organizations, setOrganizations] = useState<OrganizationItem[]>([]);
  const [sponsors, setSponsors] = useState<InternalSponsorItem[]>([]);
  const [externalAccounts, setExternalAccounts] = useState<ExternalAccountItem[]>([]);
  const [updatingUserId, setUpdatingUserId] = useState<string | null>(null);

  // Calendar picker state per external user
  const [calendarTargetUserId, setCalendarTargetUserId] = useState<string | null>(null);
  const [customExpiryDate, setCustomExpiryDate] = useState<string>("");

  const [orgName, setOrgName] = useState("");
  const [orgType, setOrgType] = useState<"CUSTOMER" | "VENDOR" | "INTERNAL">("CUSTOMER");
  const [creatingOrg, setCreatingOrg] = useState(false);

  const [inviteEmail, setInviteEmail] = useState("");
  const [inviteRole, setInviteRole] = useState<InviteRoleOption>("INTERNAL_USER");
  const [targetOrgId, setTargetOrgId] = useState("");
  const [sponsorUserId, setSponsorUserId] = useState("");
  const [accessExpiresDate, setAccessExpiresDate] = useState("");
  const [reviewDueDate, setReviewDueDate] = useState("");

  const [sendingInvite, setSendingInvite] = useState(false);
  const [latestInvite, setLatestInvite] = useState<InviteResult | null>(null);

  const [feedback, setFeedback] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const isExternalRole = inviteRole === "CUSTOMER" || inviteRole === "VENDOR";
  const todayStr = new Date().toISOString().slice(0, 10);

  const matchingExternalOrgs = useMemo(
    () =>
      organizations.filter(
        (org) => org.status === "ACTIVE" && org.type === inviteRole
      ),
    [organizations, inviteRole]
  );

  useEffect(() => {
    if (!isExternalRole) {
      setTargetOrgId("");
      return;
    }
    if (matchingExternalOrgs.length > 0) {
      const stillValid = matchingExternalOrgs.some((o) => o.id === targetOrgId);
      if (!stillValid) {
        setTargetOrgId(matchingExternalOrgs[0].id);
      }
    } else {
      setTargetOrgId("");
    }
  }, [isExternalRole, matchingExternalOrgs, targetOrgId]);

  const loadAdminLookups = useCallback(async () => {
    try {
      const [orgsRes, sponsorsRes, externalRes] = await Promise.all([
        fetch(`${getApiBaseUrl()}/organizations`, {
          headers: { "X-Correlation-ID": createCorrelationId() },
          credentials: "include",
        }),
        fetch(`${getApiBaseUrl()}/users/internal-sponsors`, {
          headers: { "X-Correlation-ID": createCorrelationId() },
          credentials: "include",
        }),
        fetch(`${getApiBaseUrl()}/users/external`, {
          headers: { "X-Correlation-ID": createCorrelationId() },
          credentials: "include",
        }),
      ]);

      if (orgsRes.ok) {
        const orgData = await orgsRes.json();
        setOrganizations(Array.isArray(orgData) ? orgData : []);
      }

      if (sponsorsRes.ok) {
        const sponsorData = await sponsorsRes.json();
        const list = Array.isArray(sponsorData) ? sponsorData : [];
        setSponsors(list);
        if (list.length > 0 && !sponsorUserId) {
          setSponsorUserId(list[0].id);
        }
      }

      if (externalRes.ok) {
        const externalData = await externalRes.json();
        setExternalAccounts(Array.isArray(externalData) ? externalData : []);
      }
    } catch {
      // Non-blocking on refresh
    }
  }, [sponsorUserId]);

  useEffect(() => {
    void loadAdminLookups();
  }, [loadAdminLookups]);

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
    const nextDate = new Date(baseMs + days * 24 * 60 * 60 * 1000);
    setCustomExpiryDate(nextDate.toISOString().slice(0, 10));
  }

  async function handleCreateOrganization(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (!orgName.trim()) return;

    setCreatingOrg(true);
    setFeedback(null);
    setError(null);

    try {
      const res = await fetch(`${getApiBaseUrl()}/organizations`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
        body: JSON.stringify({
          name: orgName.trim(),
          type: orgType,
        }),
      });

      const payload = await res.json().catch(() => ({}));
      if (!res.ok) {
        throw new Error(payload.message || `Failed to register organization (${res.status})`);
      }

      setOrgName("");
      setFeedback(`Registered ${payload.type} organization "${payload.name}".`);
      await loadAdminLookups();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not register organization.");
    } finally {
      setCreatingOrg(false);
    }
  }

  async function handleCreateInvite(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (!inviteEmail.trim()) return;

    setSendingInvite(true);
    setFeedback(null);
    setError(null);
    setLatestInvite(null);

    try {
      const body: Record<string, unknown> = {
        email: inviteEmail.trim().toLowerCase(),
        roleCode: inviteRole,
      };

      if (isExternalRole) {
        if (!targetOrgId) {
          throw new Error(`Register an active ${inviteRole} organization first.`);
        }
        if (!sponsorUserId) {
          throw new Error("Select an Internal Sponsor (Section 13.1).");
        }
        if (!accessExpiresDate) {
          throw new Error("Select an Access Expiry date (Section 13.1).");
        }

        body.organizationId = targetOrgId;
        body.sponsorUserId = sponsorUserId;
        body.accessExpiresAt = `${accessExpiresDate}T23:59:59Z`;
        if (reviewDueDate) {
          body.reviewDueAt = `${reviewDueDate}T23:59:59Z`;
        }
      }

      const res = await fetch(`${getApiBaseUrl()}/users/invitations`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
        body: JSON.stringify(body),
      });

      const payload = await res.json().catch(() => ({}));
      if (!res.ok) {
        throw new Error(payload.message || `Failed to create invitation (${res.status})`);
      }

      setLatestInvite(payload as InviteResult);
      setInviteEmail("");
      setFeedback(`Invitation created for ${payload.email} (${payload.roleCode}).`);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not create invitation.");
    } finally {
      setSendingInvite(false);
    }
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
          accessExpiresAt: endOfDayTomorrowUtcIso(),
        };
      } else {
        if (!chosenDateStr) {
          throw new Error("Please choose a new expiration date from the calendar.");
        }
        body = {
          status: "ACTIVE",
          accessExpiresAt: `${chosenDateStr}T23:59:59.000Z`,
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

      await loadAdminLookups();
    } catch (err) {
      setError(
        err instanceof Error ? err.message : "Could not update external account."
      );
    } finally {
      setUpdatingUserId(null);
    }
  }

  return (
    <section className="w-full max-w-none rounded-xl border border-gray-200 bg-white p-5 lg:p-6 shadow-sm space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-gray-100 pb-3">
        <div>
          <h2 className="text-base font-semibold text-gray-900">
            Internal Admin — Organizations &amp; User Invitations
          </h2>
          <p className="text-xs text-gray-500">
            Register organizations and invite internal or external (Customer/Vendor) users with Section 13.1 controls.
          </p>
        </div>
        <span className="rounded-full bg-indigo-50 px-2.5 py-0.5 text-xs font-medium text-indigo-700">
          INTERNAL_ADMIN
        </span>
      </div>

      {/* Top Row: Register Organization & Invite User */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <form onSubmit={handleCreateOrganization} className="space-y-3 rounded-lg border border-gray-200 p-4">
          <h3 className="text-sm font-semibold text-gray-800">Register Organization</h3>
          <div>
            <label className="block text-xs font-medium text-gray-600">Organization Name</label>
            <input
              type="text"
              required
              value={orgName}
              onChange={(e) => setOrgName(e.target.value)}
              placeholder="e.g. PT Mitra Vendor"
              className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm"
            />
          </div>
          <div>
            <label className="block text-xs font-medium text-gray-600">Organization Type</label>
            <select
              value={orgType}
              onChange={(e) =>
                setOrgType(e.target.value as "CUSTOMER" | "VENDOR" | "INTERNAL")
              }
              className="mt-1 block w-full rounded-lg border border-gray-300 bg-white px-3 py-2 text-sm"
            >
              <option value="CUSTOMER">CUSTOMER</option>
              <option value="VENDOR">VENDOR</option>
              <option value="INTERNAL">INTERNAL</option>
            </select>
          </div>
          <button
            type="submit"
            disabled={creatingOrg || !orgName.trim()}
            className="rounded-lg bg-blue-600 px-4 py-2 text-xs font-medium text-white hover:bg-blue-700 disabled:opacity-50"
          >
            {creatingOrg ? "Registering..." : "Register Organization"}
          </button>
        </form>

        <form onSubmit={handleCreateInvite} className="space-y-3 rounded-lg border border-gray-200 p-4">
          <h3 className="text-sm font-semibold text-gray-800">Invite User</h3>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div>
              <label className="block text-xs font-medium text-gray-600">Account Role</label>
              <select
                value={inviteRole}
                onChange={(e) => setInviteRole(e.target.value as InviteRoleOption)}
                className="mt-1 block w-full rounded-lg border border-gray-300 bg-white px-3 py-2 text-sm"
              >
                <option value="INTERNAL_USER">INTERNAL_USER (Internal)</option>
                <option value="APPROVER">APPROVER (Internal)</option>
                <option value="CUSTOMER">CUSTOMER (External)</option>
                <option value="VENDOR">VENDOR (External)</option>
              </select>
            </div>

            <div>
              <label className="block text-xs font-medium text-gray-600">Invitee Email</label>
              <input
                type="email"
                required
                value={inviteEmail}
                onChange={(e) => setInviteEmail(e.target.value)}
                placeholder={isExternalRole ? "contact@partner.com" : "colleague@company.local"}
                className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm"
              />
            </div>
          </div>

          {isExternalRole && (
            <>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div>
                  <label className="block text-xs font-medium text-gray-600">
                    Target {inviteRole} Organization
                  </label>
                  <select
                    required
                    value={targetOrgId}
                    onChange={(e) => setTargetOrgId(e.target.value)}
                    className="mt-1 block w-full rounded-lg border border-gray-300 bg-white px-3 py-2 text-sm"
                  >
                    {matchingExternalOrgs.length === 0 ? (
                      <option value="">No active {inviteRole} orgs</option>
                    ) : (
                      matchingExternalOrgs.map((org) => (
                        <option key={org.id} value={org.id}>
                          {org.name}
                        </option>
                      ))
                    )}
                  </select>
                </div>

                <div>
                  <label className="block text-xs font-medium text-gray-600">
                    Internal Sponsor (Section 13.1)
                  </label>
                  <select
                    required
                    value={sponsorUserId}
                    onChange={(e) => setSponsorUserId(e.target.value)}
                    className="mt-1 block w-full rounded-lg border border-gray-300 bg-white px-3 py-2 text-sm"
                  >
                    {sponsors.map((sp) => (
                      <option key={sp.id} value={sp.id}>
                        {sp.fullName} ({sp.email})
                      </option>
                    ))}
                  </select>
                </div>
              </div>

              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div>
                  <label className="block text-xs font-medium text-gray-600">
                    Access Expiry Date *
                  </label>
                  <input
                    type="date"
                    required
                    value={accessExpiresDate}
                    onChange={(e) => setAccessExpiresDate(e.target.value)}
                    className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm"
                  />
                </div>
                <div>
                  <label className="block text-xs font-medium text-gray-600">
                    Access Review Date
                  </label>
                  <input
                    type="date"
                    value={reviewDueDate}
                    onChange={(e) => setReviewDueDate(e.target.value)}
                    className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm"
                  />
                </div>
              </div>
            </>
          )}

          <button
            type="submit"
            disabled={sendingInvite || !inviteEmail.trim()}
            className="rounded-lg bg-indigo-600 px-4 py-2 text-xs font-medium text-white hover:bg-indigo-700 disabled:opacity-50"
          >
            {sendingInvite ? "Sending Invite..." : "Create Invitation"}
          </button>
        </form>
      </div>

      {latestInvite && (
        <div className="rounded-lg border border-indigo-200 bg-indigo-50 p-3.5 text-xs text-indigo-950 space-y-1">
          <p className="font-semibold">
            Invitation Link for {latestInvite.email} ({latestInvite.roleCode})
          </p>
          <p className="break-all font-mono">{latestInvite.inviteLink}</p>
        </div>
      )}

      {feedback && <p className="text-xs font-medium text-green-700">{feedback}</p>}
      {error && <p className="text-xs font-medium text-red-600">{error}</p>}

      {/* Bottom Row: Wide External Accounts Table + Side Organizations Column */}
      <div className="grid grid-cols-1 gap-6 xl:grid-cols-12">
        <div className="xl:col-span-8 min-w-0">
          <h3 className="text-xs font-semibold uppercase tracking-wider text-gray-500 mb-2">
            External Accounts — Customer &amp; Vendor ({externalAccounts.length})
          </h3>

          <div className="rounded-lg border border-gray-200">
            <table className="w-full table-fixed divide-y divide-gray-200 text-left text-xs">
              <thead>
                <tr className="bg-gray-50 text-[11px] uppercase text-gray-500">
                  <th className="w-[28%] py-2 pl-3 pr-2">Account</th>
                  <th className="w-[20%] py-2 px-2">Org / Role</th>
                  <th className="w-[20%] py-2 px-2">Sponsor</th>
                  <th className="w-[12%] py-2 px-2">Expires</th>
                  <th className="w-[10%] py-2 px-2">Status</th>
                  <th className="w-[10%] py-2 pl-2 pr-3 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-gray-100">
                {externalAccounts.length === 0 ? (
                  <tr>
                    <td colSpan={6} className="py-6 text-center text-xs text-gray-500">
                      No external accounts yet.
                    </td>
                  </tr>
                ) : (
                  externalAccounts.map((acct) => {
                    const isActive = acct.status === "ACTIVE";
                    const isPickerOpen = calendarTargetUserId === acct.userId;

                    return (
                      <tr key={acct.userId} className="align-top">
                        <td className="py-2.5 pl-3 pr-2 break-words">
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

                        <td className="py-2.5 px-2 break-words">
                          <div className="font-medium text-gray-800">{acct.organizationName}</div>
                          <div className="text-[11px] font-mono text-gray-500">{acct.roleCode}</div>
                        </td>

                        <td className="py-2.5 px-2 text-gray-700 break-words">
                          {acct.sponsorLabel}
                        </td>

                        <td className="py-2.5 px-2 text-gray-600 whitespace-nowrap">
                          {acct.accessExpiresAt
                            ? new Date(acct.accessExpiresAt).toLocaleDateString()
                            : "—"}
                        </td>

                        <td className="py-2.5 px-2 whitespace-nowrap">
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

                        <td className="py-2.5 pl-2 pr-3 text-right">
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
                            <div className="mt-2 rounded-lg border border-blue-200 bg-blue-50/70 p-2.5 text-left shadow-sm space-y-2">
                              <label className="block text-[11px] font-medium text-gray-700">
                                New Expiration Date
                              </label>
                              <input
                                type="date"
                                min={todayStr}
                                value={customExpiryDate}
                                onChange={(e) => setCustomExpiryDate(e.target.value)}
                                className="block w-full rounded border border-gray-300 bg-white px-2 py-1 text-xs text-gray-900"
                              />
                              <div className="flex flex-wrap gap-1">
                                {[7, 30, 90].map((d) => (
                                  <button
                                    key={d}
                                    type="button"
                                    onClick={() =>
                                      applyQuickDaysPreset(d, acct.accessExpiresAt)
                                    }
                                    className="rounded border border-gray-300 bg-white px-1.5 py-0.5 text-[10px] font-medium text-gray-700 hover:bg-gray-100"
                                  >
                                    +{d}d
                                  </button>
                                ))}
                              </div>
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

        {/* Side Panel: Registered Organizations */}
        <div className="xl:col-span-4 min-w-0">
          <h3 className="text-xs font-semibold uppercase tracking-wider text-gray-500 mb-2">
            Registered Organizations ({organizations.length})
          </h3>
          <div className="rounded-lg border border-gray-200 overflow-hidden">
            <table className="w-full table-fixed divide-y divide-gray-200 text-left text-xs">
              <thead>
                <tr className="bg-gray-50 text-[11px] uppercase text-gray-500">
                  <th className="w-[46%] py-2 pl-3 pr-2">Name</th>
                  <th className="w-[30%] py-2 px-2">Type</th>
                  <th className="w-[24%] py-2 pl-2 pr-3">Status</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-gray-100">
                {organizations.map((org) => (
                  <tr key={org.id}>
                    <td className="py-2 pl-3 pr-2 font-medium text-gray-900 break-words">
                      {org.name}
                    </td>
                    <td className="py-2 px-2 text-gray-700 break-words">{org.type}</td>
                    <td className="py-2 pl-2 pr-3 text-gray-600 whitespace-nowrap">
                      {org.status}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      </div>
    </section>
  );
}