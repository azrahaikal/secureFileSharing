"use client";

import { FormEvent, useCallback, useEffect, useMemo, useState } from "react";
import AdminSubNav from "../../../components/AdminSubNav";
import { normalizeRoles } from "@/services/adminAccess";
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
  organizationId?: string | null;
}

interface CurrentUserContext {
  id?: string;
  email?: string;
  organizationId?: string | null;
  roles?: unknown;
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

type InviteRoleOption =
  | "INTERNAL_ADMIN"
  | "INTERNAL_USER"
  | "APPROVER"
  | "CUSTOMER"
  | "VENDOR";

export default function AdminOnboardingPage() {
  const [authChecked, setAuthChecked] = useState(false);
  const [currentUser, setCurrentUser] = useState<CurrentUserContext | null>(null);
  const [roles, setRoles] = useState<string[]>([]);

  const isSuperAdmin = roles.includes("SUPER_ADMIN");
  const isInternalAdmin = roles.includes("INTERNAL_ADMIN");
  const canAccessOnboarding = isSuperAdmin || isInternalAdmin;

  const [organizations, setOrganizations] = useState<OrganizationItem[]>([]);
  const [sponsors, setSponsors] = useState<InternalSponsorItem[]>([]);

  const [orgName, setOrgName] = useState("");
  const [orgType, setOrgType] = useState<"CUSTOMER" | "VENDOR" | "INTERNAL">("CUSTOMER");
  const [creatingOrg, setCreatingOrg] = useState(false);

  const [inviteEmail, setInviteEmail] = useState("");
  const [inviteRole, setInviteRole] = useState<InviteRoleOption>("INTERNAL_USER");
  const [internalOrgId, setInternalOrgId] = useState("");
  const [targetOrgId, setTargetOrgId] = useState("");
  const [sponsorUserId, setSponsorUserId] = useState("");
  const [accessExpiresDate, setAccessExpiresDate] = useState("");
  const [reviewDueDate, setReviewDueDate] = useState("");

  const [sendingInvite, setSendingInvite] = useState(false);
  const [latestInvite, setLatestInvite] = useState<InviteResult | null>(null);
  const [feedback, setFeedback] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const isExternalRole = inviteRole === "CUSTOMER" || inviteRole === "VENDOR";
  const isInternalRole = !isExternalRole;

  const availableInviteRoles = useMemo<InviteRoleOption[]>(() => {
    if (isSuperAdmin) {
      return ["INTERNAL_ADMIN", "INTERNAL_USER", "APPROVER", "CUSTOMER", "VENDOR"];
    }
    return ["INTERNAL_USER", "APPROVER", "CUSTOMER", "VENDOR"];
  }, [isSuperAdmin]);

  useEffect(() => {
    if (!availableInviteRoles.includes(inviteRole)) {
      setInviteRole("INTERNAL_USER");
    }
  }, [availableInviteRoles, inviteRole]);

  const internalOrgs = useMemo(() => {
    const list = organizations.filter(
      (org) => org.type?.toUpperCase() === "INTERNAL"
    );
    if (isSuperAdmin) {
      return list;
    }
    if (currentUser?.organizationId) {
      return list.filter((org) => org.id === currentUser.organizationId);
    }
    return [];
  }, [organizations, isSuperAdmin, currentUser?.organizationId]);

  const matchingExternalOrgs = useMemo(
    () =>
      organizations.filter(
        (org) =>
          org.status?.toUpperCase() === "ACTIVE" &&
          org.type?.toUpperCase() === inviteRole
      ),
    [organizations, inviteRole]
  );

  const effectiveSponsorOrgId = useMemo(() => {
    if (isInternalAdmin && currentUser?.organizationId) {
      return currentUser.organizationId;
    }
    return internalOrgId;
  }, [isInternalAdmin, currentUser?.organizationId, internalOrgId]);

  const scopedSponsors = useMemo(() => {
    if (!effectiveSponsorOrgId) {
      return sponsors;
    }
    const matching = sponsors.filter(
      (sp) => !sp.organizationId || sp.organizationId === effectiveSponsorOrgId
    );
    return matching.length > 0 ? matching : sponsors;
  }, [sponsors, effectiveSponsorOrgId]);

  // Keep internal organization selection synced with role & admin scope
  useEffect(() => {
    if (isInternalAdmin && currentUser?.organizationId) {
      setInternalOrgId(currentUser.organizationId);
      return;
    }
    if (internalOrgs.length === 0) {
      setInternalOrgId("");
      return;
    }
    const stillValid = internalOrgs.some((o) => o.id === internalOrgId);
    if (!stillValid) {
      setInternalOrgId(internalOrgs[0].id);
    }
  }, [isInternalAdmin, currentUser?.organizationId, internalOrgs, internalOrgId]);

  // Keep external org selection synced with role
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

  // Keep sponsor selection valid inside the active/selected internal unit
  useEffect(() => {
    if (!isExternalRole) return;
    if (isInternalAdmin && currentUser?.id) {
      const existsInScoped = scopedSponsors.some((s) => s.id === sponsorUserId);
      if (!existsInScoped) {
        const selfMatch = scopedSponsors.find((s) => s.id === currentUser.id);
        setSponsorUserId(selfMatch?.id ?? scopedSponsors[0]?.id ?? "");
      }
      return;
    }
    if (scopedSponsors.length > 0) {
      const stillValid = scopedSponsors.some((s) => s.id === sponsorUserId);
      if (!stillValid) {
        setSponsorUserId(scopedSponsors[0].id);
      }
    } else {
      setSponsorUserId("");
    }
  }, [isExternalRole, isInternalAdmin, currentUser?.id, scopedSponsors, sponsorUserId]);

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
        setSponsors(Array.isArray(sponsorData) ? sponsorData : []);
      }
    } catch {
      // Non-blocking lookup failure
    }
  }, []);

  useEffect(() => {
    let active = true;
    fetch(`${getApiBaseUrl()}/auth/me`, {
      headers: { "X-Correlation-ID": createCorrelationId() },
      credentials: "include",
    })
      .then((res) => (res.ok ? res.json() : null))
      .then((me: CurrentUserContext | null) => {
        if (!active) return;
        const normalized = normalizeRoles(me?.roles);
        setCurrentUser(me);
        setRoles(normalized);
        setAuthChecked(true);
        if (normalized.includes("SUPER_ADMIN") || normalized.includes("INTERNAL_ADMIN")) {
          void loadLookups();
        }
      })
      .catch(() => {
        if (!active) return;
        setCurrentUser(null);
        setRoles([]);
        setAuthChecked(true);
      });

    return () => {
      active = false;
    };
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
      setFeedback(
        `Registered ${payload.type} organization "${payload.name}" (status: ${payload.status ?? "INACTIVE"}).`
      );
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
      if (inviteRole === "INTERNAL_ADMIN" && !isSuperAdmin) {
        throw new Error("Only SUPER_ADMIN can invite an INTERNAL_ADMIN.");
      }

      const body: Record<string, unknown> = {
        email: inviteEmail.trim().toLowerCase(),
        roleCode: inviteRole,
      };

      if (isInternalRole) {
        const resolvedOrgId = isInternalAdmin
          ? currentUser?.organizationId ?? ""
          : internalOrgId;

        if (!resolvedOrgId) {
          throw new Error("Select an Internal Organization for this account.");
        }
        body.organizationId = resolvedOrgId;
      } else {
        if (!targetOrgId) {
          throw new Error(`Register an active ${inviteRole} organization first.`);
        }
        if (!accessExpiresDate) {
          throw new Error("Select an Access Expiry date.");
        }

        const resolvedSponsorOrgId = isInternalAdmin
          ? currentUser?.organizationId ?? ""
          : internalOrgId;

        const resolvedSponsorUserId = isInternalAdmin
          ? sponsorUserId || currentUser?.id || ""
          : sponsorUserId;

        if (!resolvedSponsorUserId) {
          throw new Error("Select an Internal Sponsor.");
        }

        body.organizationId = targetOrgId;
        body.sponsorUserId = resolvedSponsorUserId;
        if (resolvedSponsorOrgId) {
          body.sponsorOrganizationId = resolvedSponsorOrgId;
        }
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

        {!authChecked ? (
          <p className="text-sm text-gray-500">Checking permissions...</p>
        ) : !canAccessOnboarding ? (
          <div className="rounded-lg border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800">
            Access denied: SUPER_ADMIN or INTERNAL_ADMIN role is required to view /admin/onboarding.
          </div>
        ) : (
          <>
            <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
              {/* Register Organization (SUPER_ADMIN only) */}
              {isSuperAdmin || isInternalAdmin ? (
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
              ) : (
                <div className="space-y-2 rounded-lg border border-gray-200 bg-gray-50 p-5 text-sm text-gray-700">
                  <h2 className="text-sm font-semibold text-gray-900">Organization Registration</h2>
                  <p>
                    Only <span className="font-medium">SUPER_ADMIN</span> can register new
                    organizations or invite <span className="font-medium">INTERNAL_ADMIN</span>{" "}
                    accounts. Your invitations are scoped to your internal unit.
                  </p>
                </div>
              )}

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
                      {isSuperAdmin && (
                        <option value="INTERNAL_ADMIN">INTERNAL_ADMIN (Unit Admin)</option>
                      )}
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

                {isInternalRole && (
                  <div>
                    <label className="block text-xs font-medium text-gray-800">
                      Internal Organization (Unit)
                    </label>
                    <select
                      required
                      disabled={isInternalAdmin}
                      value={internalOrgId}
                      onChange={(e) => setInternalOrgId(e.target.value)}
                      className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 disabled:bg-gray-100 focus:border-blue-600 focus:outline-none"
                    >
                      {internalOrgs.length === 0 ? (
                        <option value="">No internal organization available</option>
                      ) : (
                        internalOrgs.map((org) => (
                          <option key={org.id} value={org.id}>
                            {org.name} ({org.status})
                          </option>
                        ))
                      )}
                    </select>
                  </div>
                )}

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
                          Sponsoring Internal Unit
                        </label>
                        <select
                          required
                          disabled={isInternalAdmin}
                          value={internalOrgId}
                          onChange={(e) => setInternalOrgId(e.target.value)}
                          className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 disabled:bg-gray-100 focus:border-blue-600 focus:outline-none"
                        >
                          {internalOrgs.length === 0 ? (
                            <option value="">No internal unit available</option>
                          ) : (
                            internalOrgs.map((org) => (
                              <option key={org.id} value={org.id}>
                                {org.name}
                              </option>
                            ))
                          )}
                        </select>
                      </div>
                    </div>

                    <div>
                      <label className="block text-xs font-medium text-gray-800">
                        Internal Sponsor
                      </label>
                      <select
                        required
                        value={sponsorUserId}
                        onChange={(e) => setSponsorUserId(e.target.value)}
                        className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-950 placeholder:text-gray-400 focus:border-blue-600 focus:outline-none"
                      >
                        {scopedSponsors.length === 0 ? (
                          <option value="">No sponsors available</option>
                        ) : (
                          scopedSponsors.map((sp) => (
                            <option key={sp.id} value={sp.id}>
                              {sp.fullName} ({sp.email})
                            </option>
                          ))
                        )}
                      </select>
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
              <div className="mt-6 space-y-1 rounded-lg border border-indigo-200 bg-indigo-50 p-4 text-xs text-indigo-950">
                <p className="font-semibold">
                  Invitation Link for {latestInvite.email} ({latestInvite.roleCode})
                </p>
                <p className="break-all font-mono">{latestInvite.inviteLink}</p>
              </div>
            )}

            {feedback && <p className="mt-4 text-xs font-medium text-green-700">{feedback}</p>}
            {error && <p className="mt-4 text-xs font-medium text-red-600">{error}</p>}
          </>
        )}
      </div>
    </main>
  );
}