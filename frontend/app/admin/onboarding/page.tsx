"use client";

import { FormEvent, useCallback, useEffect, useMemo, useState } from "react";
import AdminSubNav from "../../../components/AdminSubNav";
import { createCorrelationId, getApiBaseUrl } from "../../../services/api";

interface OrganizationItem {
  id: string;
  name: string;
  type: "INTERNAL" | "CUSTOMER" | "VENDOR" | string;
  status: string;
}

interface InternalSponsorItem {
  id: string;
  fullName: string;
  email: string;
}

interface InviteResult {
  invitationId: string;
  email: string;
  roleCode: string;
  expiresAt: string;
  inviteToken: string;
  inviteLink: string;
}

interface InviteResult {
  invitationId: string;
  email: string;
  roleCode: string;
  expiresAt: string;
  inviteToken: string;
  inviteLink: string;
  emailSent?: boolean;
}

type InviteRoleOption = "INTERNAL_USER" | "APPROVER" | "CUSTOMER" | "VENDOR";

export default function AdminOnboardingPage() {
  const [organizations, setOrganizations] = useState<OrganizationItem[]>([]);
  const [sponsors, setSponsors] = useState<InternalSponsorItem[]>([]);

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

  const loadLookups = useCallback(async () => {
    try {
      const [orgsRes, sponsorsRes] = await Promise.all([
        fetch(`${getApiBaseUrl()}/organizations`, {
          headers: { "X-Correlation-ID": createCorrelationId() },
          credentials: "include",
        }),
        fetch(`${getApiBaseUrl()}/users/internal-sponsors`, {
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
    } catch {
      // Non-blocking
    }
  }, [sponsorUserId]);

  useEffect(() => {
    void loadLookups();
  }, [loadLookups]);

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
      await loadLookups();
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
      setFeedback(
        payload.emailSent
          ? `Invitation created and emailed to ${payload.email} (${payload.roleCode}).`
          : `Invitation created for ${payload.email} (${payload.roleCode}), but email delivery failed—share the link below manually.`
      );
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not create invitation.");
    } finally {
      setSendingInvite(false);
    }
  }

  return (
    <main className="min-h-screen bg-gray-50 px-4 py-8 lg:px-8">
      <div className="mx-auto max-w-[1440px] rounded-xl border border-gray-300 bg-white p-6 shadow-sm">
        <AdminSubNav />

        <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
          {/* Register Organization */}
          <form
            onSubmit={handleCreateOrganization}
            className="space-y-4 rounded-lg border border-gray-300 p-5"
          >
            <h2 className="text-sm font-semibold text-gray-900">Register Organization</h2>
            <div>
              <label className="block text-xs font-medium text-gray-800">
                Organization Name
              </label>
              <input
                type="text"
                required
                value={orgName}
                onChange={(e) => setOrgName(e.target.value)}
                placeholder="e.g. PT Mitra Vendor"
                className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
              />
            </div>

            <div>
              <label className="block text-xs font-medium text-gray-800">
                Organization Type
              </label>
              <select
                value={orgType}
                onChange={(e) =>
                  setOrgType(e.target.value as "INTERNAL" | "VENDOR" | "CUSTOMER")
                }
                className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
              >
                <option value="INTERNAL">INTERNAL</option>
                <option value="VENDOR">VENDOR</option>
                <option value="CUSTOMER">CUSTOMER</option>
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

          {/* Invite User */}
          <form
            onSubmit={handleCreateInvite}
            className="space-y-4 rounded-lg border border-gray-300 p-5"
          >
            <h2 className="text-sm font-semibold text-gray-900">Invite User</h2>
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <label className="block text-xs font-medium text-gray-800">Account Role</label>
                <select
                  value={inviteRole}
                  onChange={(e) => setInviteRole(e.target.value as InviteRoleOption)}
                  className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
                >
                  <option value="INTERNAL_USER">INTERNAL_USER (Internal)</option>
                  <option value="APPROVER">APPROVER (Internal)</option>
                  <option value="CUSTOMER">CUSTOMER (External)</option>
                  <option value="VENDOR">VENDOR (External)</option>
                </select>
              </div>

              <div>
                <label className="block text-xs font-medium text-gray-800">Invitee Email</label>
                <input
                  type="email"
                  required
                  value={inviteEmail}
                  onChange={(e) => setInviteEmail(e.target.value)}
                  placeholder={isExternalRole ? "contact@partner.com" : "colleague@company.local"}
                  className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
                />
              </div>
            </div>

            {isExternalRole && (
              <>
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                  <div>
                    <label className="block text-xs font-medium text-gray-800">
                      Target {inviteRole} Organization
                    </label>
                    <select
                      required
                      value={targetOrgId}
                      onChange={(e) => setTargetOrgId(e.target.value)}
                      className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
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
                    <label className="block text-xs font-medium text-gray-800">
                      Internal Sponsor (Section 13.1)
                    </label>
                    <select
                      required
                      value={sponsorUserId}
                      onChange={(e) => setSponsorUserId(e.target.value)}
                      className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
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
                      className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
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
                      className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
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
          <div className="mt-6 rounded-lg border border-indigo-200 bg-indigo-50 p-4 text-xs text-indigo-950 space-y-1">
            <p className="font-semibold">
              Invitation Link for {latestInvite.email} ({latestInvite.roleCode})
            </p>
            <p className="break-all font-mono">{latestInvite.inviteLink}</p>
          </div>
        )}

        {feedback && <p className="mt-4 text-xs font-medium text-green-700">{feedback}</p>}
        {error && <p className="mt-4 text-xs font-medium text-red-600">{error}</p>}
      </div>
    </main>
  );
}