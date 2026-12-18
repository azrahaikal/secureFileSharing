"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { createCorrelationId, getApiBaseUrl } from "../../services/api";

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

export default function ApprovalsPage() {
  const [items, setItems] = useState<PendingApproval[]>([]);
  const [comments, setComments] = useState<Record<string, string>>({});
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);

  async function loadPending() {
    setLoading(true);
    setError(null);
    try {
      const res = await fetch(`${getApiBaseUrl()}/approvals/pending`, {
        headers: {
          "X-Correlation-ID": createCorrelationId(),
        },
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
  }

  useEffect(() => {
    void loadPending();
  }, []);

  async function submitDecision(id: string, decision: "APPROVED" | "REJECTED") {
    setBusyId(id);
    setError(null);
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
      void loadPending();
    } catch {
      setError("Network error while submitting decision.");
    } finally {
      setBusyId(null);
    }
  }

  return (
    <main className="mx-auto max-w-4xl p-6">
      <div className="mb-6 flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-semibold text-gray-900">Pending Approvals</h1>
          <p className="text-sm text-gray-500">
            Review outbound share requests and inbound external uploads.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <Link
            href="/"
            className="rounded-lg border border-gray-300 px-3 py-1.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
          >
            Back
          </Link>
          <button
            onClick={() => void loadPending()}
            className="rounded-lg border border-gray-300 px-3 py-1.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
          >
            Refresh
          </button>
        </div>
      </div>

      {error && (
        <div className="mb-4 rounded-lg bg-red-50 px-4 py-3 text-sm text-red-700">
          {error}
        </div>
      )}

      {loading ? (
        <p className="text-sm text-gray-500">Loading queue...</p>
      ) : items.length === 0 ? (
        <div className="rounded-xl border border-dashed border-gray-300 p-8 text-center text-sm text-gray-500">
          No pending approvals awaiting your review.
        </div>
      ) : (
        <div className="space-y-4">
          {items.map((item) => (
            <div
              key={item.id}
              className="rounded-xl border border-gray-200 bg-white p-5 shadow-sm"
            >
              <div className="flex flex-wrap items-start justify-between gap-2">
                <div>
                  <span className="inline-block rounded-full bg-blue-50 px-2.5 py-0.5 text-xs font-medium text-blue-700">
                    {item.requestType === "OUTBOUND_SHARE"
                      ? `OUTBOUND SHARE · ${item.scopeType}`
                      : "INBOUND UPLOAD"}
                  </span>
                  <h2 className="mt-2 text-base font-semibold text-gray-900">
                    {item.requestType === "OUTBOUND_SHARE"
                      ? `To: ${item.targetEmail}`
                      : `File: ${item.relativePath || "External Upload"}`}
                  </h2>
                  <p className="text-xs text-gray-500">
                    Requested by {item.requesterEmail} ·{" "}
                    {new Date(item.createdAt).toLocaleString()}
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
                <p className="mt-3 rounded-md bg-gray-50 px-3 py-2 text-sm text-gray-700">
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
                    disabled={busyId === item.id}
                    onClick={() => void submitDecision(item.id, "REJECTED")}
                    className="rounded-lg border border-red-300 px-4 py-2 text-sm font-medium text-red-700 hover:bg-red-50 disabled:opacity-50"
                  >
                    Reject
                  </button>
                  <button
                    disabled={busyId === item.id}
                    onClick={() => void submitDecision(item.id, "APPROVED")}
                    className="rounded-lg bg-green-600 px-4 py-2 text-sm font-medium text-white hover:bg-green-700 disabled:opacity-50"
                  >
                    Approve
                  </button>
                </div>
              </div>
            </div>
          ))}
        </div>
      )}
    </main>
  );
}