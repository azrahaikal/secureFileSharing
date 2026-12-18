"use client";

import { useState } from "react";
import { createCorrelationId, getApiBaseUrl } from "../services/api";

export type ShareScope = "PROJECT" | "FOLDER" | "DOCUMENT";

interface ShareModalProps {
  isOpen: boolean;
  onClose: () => void;
  scopeType: ShareScope;
  projectId?: string;
  folderPath?: string;
  documentId?: string;
  targetLabel: string;
  onSuccess?: () => void;
}

export function ShareModal({
  isOpen,
  onClose,
  scopeType,
  projectId,
  folderPath,
  documentId,
  targetLabel,
  onSuccess,
}: ShareModalProps) {
  const [targetEmail, setTargetEmail] = useState("");
  const [permission, setPermission] = useState("VIEW_DOWNLOAD");
  const [expiresAt, setExpiresAt] = useState("");
  const [reason, setReason] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [feedback, setFeedback] = useState<{ type: "ok" | "error"; text: string } | null>(null);

  if (!isOpen) return null;

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    setFeedback(null);

    if (!targetEmail.trim()) {
      setFeedback({ type: "error", text: "Please enter a recipient email address." });
      return;
    }

    setSubmitting(true);
    try {
      const res = await fetch(`${getApiBaseUrl()}/shares`, {
        method: "POST",
        credentials: "include",
        headers: {
          "Content-Type": "application/json",
          "X-Correlation-ID": createCorrelationId(),
        },
        body: JSON.stringify({
          scopeType,
          projectId: projectId || null,
          folderPath: scopeType === "FOLDER" ? folderPath : null,
          documentId: scopeType === "DOCUMENT" ? documentId : null,
          targetEmail: targetEmail.trim(),
          permission,
          expiresAt: expiresAt ? new Date(expiresAt).toISOString() : null,
          reason: reason.trim() || null,
        }),
      });

      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        setFeedback({ type: "error", text: data.message || "Failed to submit share request." });
        return;
      }

      // Generic anti-enumeration confirmation from backend
      setFeedback({
        type: "ok",
        text: data.message || "Share request submitted for approval.",
      });
      setTargetEmail("");
      setExpiresAt("");
      setReason("");
      onSuccess?.();
    } catch {
      setFeedback({ type: "error", text: "Network error while submitting share request." });
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4">
      <div className="w-full max-w-md rounded-xl bg-white p-6 shadow-xl">
        <div className="mb-4 flex items-start justify-between">
          <div>
            <h2 className="text-lg font-semibold text-gray-900">Share {scopeType}</h2>
            <p className="mt-0.5 text-sm text-gray-500">{targetLabel}</p>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="rounded-md px-2 py-1 text-sm text-gray-500 hover:bg-gray-100"
          >
            ✕
          </button>
        </div>

        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label className="mb-1 block text-sm font-medium text-gray-700">
              Recipient Email
            </label>
            <input
              type="email"
              required
              autoComplete="off"
              placeholder="name@company.com"
              value={targetEmail}
              onChange={(e) => setTargetEmail(e.target.value)}
              className="w-full rounded-lg border border-gray-300 px-3 py-2 text-sm focus:border-blue-600 focus:outline-none"
            />
            <p className="mt-1 text-xs text-gray-500">
              Enter the exact email manually. Access requires approval before activation.
            </p>
          </div>

          <div>
            <label className="mb-1 block text-sm font-medium text-gray-700">
              Permission
            </label>
            <select
              value={permission}
              onChange={(e) => setPermission(e.target.value)}
              className="w-full rounded-lg border border-gray-300 px-3 py-2 text-sm focus:border-blue-600 focus:outline-none"
            >
              <option value="VIEW_DOWNLOAD">View &amp; Download</option>
            </select>
          </div>

          <div>
            <label className="mb-1 block text-sm font-medium text-gray-700">
              Expiration Date (optional)
            </label>
            <input
              type="datetime-local"
              value={expiresAt}
              onChange={(e) => setExpiresAt(e.target.value)}
              className="w-full rounded-lg border border-gray-300 px-3 py-2 text-sm focus:border-blue-600 focus:outline-none"
            />
          </div>

          <div>
            <label className="mb-1 block text-sm font-medium text-gray-700">
              Reason
            </label>
            <textarea
              rows={2}
              placeholder="Business justification for this share..."
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              className="w-full rounded-lg border border-gray-300 px-3 py-2 text-sm focus:border-blue-600 focus:outline-none"
            />
          </div>

          {feedback && (
            <div
              className={`rounded-lg px-3 py-2 text-sm ${
                feedback.type === "ok"
                  ? "bg-green-50 text-green-800"
                  : "bg-red-50 text-red-700"
              }`}
            >
              {feedback.text}
            </div>
          )}

          <div className="flex justify-end gap-2 pt-2">
            <button
              type="button"
              onClick={onClose}
              className="rounded-lg border border-gray-300 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-50"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={submitting}
              className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
            >
              {submitting ? "Submitting..." : "Request Share"}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}