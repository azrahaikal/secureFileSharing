"use client";

import { useEffect, useState } from "react";

interface ShareRecord {
  id: string;
  scopeType: "PROJECT" | "FOLDER" | "DOCUMENT";
  projectId: string | null;
  folderPath: string | null;
  documentId: string | null;
  targetEmail: string;
  permission: string;
  status: string;
  requiredApprovals: number;
  approvedCount: number;
  expiresAt: string | null;
  reason: string | null;
  createdAt: string;
}

export function SharesPanel() {
  const [outgoing, setOutgoing] = useState<ShareRecord[]>([]);
  const [incoming, setIncoming] = useState<ShareRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  async function loadShares() {
    setLoading(true);
    setError(null);
    try {
      const res = await fetch("/api/v1/shares", { credentials: "include" });
      if (!res.ok) {
        const data = await res.json().catch(() => ({}));
        setError(data.message || "Unable to load shares.");
        return;
      }
      const data = await res.json();
      setOutgoing(data.outgoing || []);
      setIncoming(data.incoming || []);
    } catch {
      setError("Network error while loading shares.");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    loadShares();
  }, []);

  async function handleRevoke(shareId: string) {
    const res = await fetch(`/api/v1/shares/${shareId}`, {
      method: "DELETE",
      credentials: "include",
    });
    if (res.ok) {
      loadShares();
    }
  }

  if (loading) return <p className="text-sm text-gray-500">Loading shares...</p>;
  if (error) return <p className="text-sm text-red-600">{error}</p>;

  return (
    <div className="space-y-8">
      <section>
        <h3 className="mb-3 text-base font-semibold text-gray-900">Outgoing Share Requests</h3>
        {outgoing.length === 0 ? (
          <p className="text-sm text-gray-500">No outgoing shares yet.</p>
        ) : (
          <div className="overflow-x-auto rounded-lg border border-gray-200">
            <table className="w-full text-left text-sm">
              <thead className="bg-gray-50 text-xs uppercase text-gray-500">
                <tr>
                  <th className="px-4 py-2.5">Scope</th>
                  <th className="px-4 py-2.5">Recipient</th>
                  <th className="px-4 py-2.5">Status</th>
                  <th className="px-4 py-2.5">Approvals</th>
                  <th className="px-4 py-2.5">Expires</th>
                  <th className="px-4 py-2.5 text-right">Action</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-gray-200 bg-white">
                {outgoing.map((s) => (
                  <tr key={s.id}>
                    <td className="px-4 py-2.5 font-medium">
                      {s.scopeType}
                      {s.folderPath ? ` (${s.folderPath})` : ""}
                    </td>
                    <td className="px-4 py-2.5">{s.targetEmail}</td>
                    <td className="px-4 py-2.5">
                      <span className="rounded-full bg-gray-100 px-2.5 py-0.5 text-xs font-medium text-gray-700">
                        {s.status}
                      </span>
                    </td>
                    <td className="px-4 py-2.5">
                      {s.approvedCount} / {s.requiredApprovals}
                    </td>
                    <td className="px-4 py-2.5 text-gray-500">
                      {s.expiresAt ? new Date(s.expiresAt).toLocaleDateString() : "Never"}
                    </td>
                    <td className="px-4 py-2.5 text-right">
                      {(s.status === "ACTIVE" || s.status === "PENDING_APPROVAL") && (
                        <button
                          onClick={() => handleRevoke(s.id)}
                          className="rounded-md border border-red-200 px-2.5 py-1 text-xs font-medium text-red-700 hover:bg-red-50"
                        >
                          Revoke
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <section>
        <h3 className="mb-3 text-base font-semibold text-gray-900">Shared With Me</h3>
        {incoming.length === 0 ? (
          <p className="text-sm text-gray-500">No active shares granted to your account.</p>
        ) : (
          <div className="overflow-x-auto rounded-lg border border-gray-200">
            <table className="w-full text-left text-sm">
              <thead className="bg-gray-50 text-xs uppercase text-gray-500">
                <tr>
                  <th className="px-4 py-2.5">Scope</th>
                  <th className="px-4 py-2.5">Target</th>
                  <th className="px-4 py-2.5">Permission</th>
                  <th className="px-4 py-2.5">Expires</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-gray-200 bg-white">
                {incoming.map((s) => (
                  <tr key={s.id}>
                    <td className="px-4 py-2.5 font-medium">{s.scopeType}</td>
                    <td className="px-4 py-2.5">{s.folderPath || s.documentId || s.projectId}</td>
                    <td className="px-4 py-2.5">{s.permission}</td>
                    <td className="px-4 py-2.5 text-gray-500">
                      {s.expiresAt ? new Date(s.expiresAt).toLocaleDateString() : "Never"}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  );
}