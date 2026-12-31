"use client";

import { useCallback, useEffect, useState } from "react";
import AdminSubNav from "../../../components/AdminSubNav";
import { createCorrelationId, getApiBaseUrl } from "../../../services/api";
import { useCurrentUser } from "../../../hooks/useCurrentUser";

interface PendingApproval {
  id: string;
  requestType: "OUTBOUND_SHARE" | "INBOUND_UPLOAD";
  requesterEmail: string;
  requiredApprovals: number;
  approvedCount: number;
  createdAt: string;
  scopeType?: string;
  folderPath?: string;
  targetEmail?: string;
  permission?: string;
  reason?: string;
  expiresAt?: string;
  relativePath?: string;
  classification?: string;
}

const ALLOWED_APPROVAL_ROLES = new Set(["APPROVER", "SUPER_ADMIN"]);

export default function AdminApprovalsPage() {
  const { user: currentUser, loading: userLoading, error: userError } = useCurrentUser();
  const [items, setItems] = useState<PendingApproval[]>([]);
  const [comments, setComments] = useState<Record<string, string>>({});
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [feedback, setFeedback] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);

  const canAccessApprovals = Boolean(
    currentUser?.roles?.some((role) => ALLOWED_APPROVAL_ROLES.has(role))
  );

  const loadPending = useCallback(async () => {
    if (!canAccessApprovals) {
      setLoading(false);
      return;
    }

    setLoading(true);
    setError(null);
    try {
      const res = await fetch(`${getApiBaseUrl()}/approvals/pending`, {
        headers: { "X-Correlation-ID": createCorrelationId() },
        credentials: "include",
      });
      if (!res.ok) {
        const data = await res.json().catch(() => ({}));
        setError(data.message || "Unable to load pending approvals.");
        return;
      }
      setItems(await res.json());
    } catch {
      setError("Network error while loading approvals.");
    } finally {
      setLoading(false);
    }
  }, [canAccessApprovals]);

  useEffect(() => {
    if (userLoading) return;
    if (!canAccessApprovals) {
      setLoading(false);
      return;
    }
    void loadPending();
  }, [canAccessApprovals, loadPending, userLoading]);

  async function submitDecision(id: string, decision: "APPROVED" | "REJECTED") {
    setBusyId(id);
    setError(null);
    setFeedback(null);
    try {
      const res = await fetch(`${getApiBaseUrl()}/approvals/${id}/decision`, {
        method: "POST",
        credentials: "include",
        headers: {
          "Content-Type": "application/json",
          "X-Correlation-ID": createCorrelationId(),
        },
        body: JSON.stringify({
          decision,
          comments: comments[id]?.trim() || null,
        }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        setError(data.message || "Failed to record decision.");
        return;
      }
      setComments((prev) => {
        const next = { ...prev };
        delete next[id];
        return next;
      });
      setFeedback(`Request marked as ${decision}.`);
      await loadPending();
    } catch {
      setError("Network error while submitting decision.");
    } finally {
      setBusyId(null);
    }
  }

  return (
    <main className="min-h-screen bg-gray-50 px-4 py-8 lg:px-8">
      <div className="mx-auto max-w-[1440px] rounded-xl border border-gray-300 bg-white p-6 shadow-sm">
        <AdminSubNav />

        {userLoading ? (
          <p className="py-6 text-center text-xs text-gray-500">Checking permissions...</p>
        ) : !canAccessApprovals ? (
          <div className="rounded-lg border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800">
            {userError ||
              error ||
              "Access denied: only APPROVER and SUPER_ADMIN can access /admin/approvals."}
          </div>
        ) : (
          <>
            <div className="mb-4 flex items-center justify-between">
              <div>
                <h1 className="text-base font-semibold text-gray-900">Pending Approvals</h1>
                <p className="text-xs text-gray-500">
                  Review outbound share requests and inbound external uploads.
                </p>
              </div>
              <button
                type="button"
                onClick={() => void loadPending()}
                className="rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs font-medium text-gray-700 hover:bg-gray-200"
              >
                Refresh
              </button>
            </div>

            {feedback && <p className="mb-4 text-xs font-medium text-green-700">{feedback}</p>}
            {error && (
              <div className="mb-4 rounded-lg border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800">
                {error}
              </div>
            )}

            {loading ? (
              <p className="py-6 text-center text-xs text-gray-500">Loading queue...</p>
            ) : items.length === 0 ? (
              <div className="rounded-lg border border-dashed border-gray-300 bg-gray-50 p-8 text-center text-xs text-gray-500">
                No pending approvals awaiting your review.
              </div>
            ) : (
              <div className="space-y-4">
                {items.map((item) => (
                  <div
                    key={item.id}
                    className="rounded-lg border border-gray-300 bg-white p-4"
                  >
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <div>
                        <span className="inline-block rounded-full bg-blue-50 px-2.5 py-0.5 text-[11px] font-medium text-blue-700">
                          {item.requestType === "OUTBOUND_SHARE"
                            ? `OUTBOUND SHARE · ${item.scopeType}`
                            : "INBOUND UPLOAD"}
                        </span>
                        <h2 className="mt-2 text-sm font-semibold text-gray-900">
                          {item.requestType === "OUTBOUND_SHARE"
                            ? `To: ${item.targetEmail}`
                            : `File: ${item.relativePath || "External Upload"}`}
                        </h2>
                        <p className="text-xs text-gray-500">
                          Requested by {item.requesterEmail} ·{" "}
                          {new Date(item.createdAt).toLocaleString()}
                          <br />
                          Addressed to {item.targetEmail || "N/A"}{" "}
                        </p>
                      </div>
                      <div className="text-right text-xs text-gray-600">
                        <div>
                          Approvals: <strong>{item.approvedCount}</strong> / {item.requiredApprovals}
                        </div>
                        {item.classification && <div>Class: {item.classification}</div>}
                      </div>
                    </div>

                    {item.reason && (
                      <p className="mt-3 rounded-md bg-gray-50 px-3 py-2 text-xs text-gray-700">
                        <strong>Reason:</strong> {item.reason}
                      </p>
                    )}

                    <div className="mt-4 flex flex-col gap-3 sm:flex-row sm:items-center">
                      <input
                        type="text"
                        placeholder="Optional reviewer comment..."
                        value={comments[item.id] || ""}
                        onChange={(e) =>
                          setComments((prev) => ({ ...prev, [item.id]: e.target.value }))
                        }
                        className="flex-1 rounded-lg border border-gray-300 px-3 py-2 text-sm focus:border-blue-600 focus:outline-none"
                      />
                      <div className="flex gap-2">
                        <button
                          type="button"
                          disabled={busyId === item.id}
                          onClick={() => void submitDecision(item.id, "REJECTED")}
                          className="rounded-lg border border-red-200 bg-red-50 px-3 py-1.5 text-xs font-medium text-red-700 hover:bg-red-100 disabled:opacity-50"
                        >
                          Reject
                        </button>
                        <button
                          type="button"
                          disabled={busyId === item.id}
                          onClick={() => void submitDecision(item.id, "APPROVED")}
                          className="rounded-lg bg-green-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-green-700 disabled:opacity-50"
                        >
                          Approve
                        </button>
                      </div>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </>
        )}
      </div>
    </main>
  );
}