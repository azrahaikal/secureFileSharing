"use client";

import { FormEvent, Suspense, useEffect, useState } from "react";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { QRCodeSVG } from "qrcode.react";
import { createCorrelationId, getApiBaseUrl } from "../../services/api";

interface InvitePreview {
  email: string;
  roleCode: string;
  organizationName: string;
  expiresAt: string;
}

interface AcceptedInviteResponse {
  userId: string;
  email: string;
  role: string;
  totpSecret: string;
  otpauthUri: string;
  message?: string;
}

function AcceptInviteForm() {
  const searchParams = useSearchParams();
  const tokenFromQuery = searchParams.get("token") ?? "";

  const [token, setToken] = useState(tokenFromQuery);
  const [preview, setPreview] = useState<InvitePreview | null>(null);
  const [checkingInvite, setCheckingInvite] = useState<boolean>(Boolean(tokenFromQuery));
  const [invalidInviteMessage, setInvalidInviteMessage] = useState<string | null>(null);

  const [fullName, setFullName] = useState("");
  const [password, setPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [activatedResult, setActivatedResult] = useState<AcceptedInviteResponse | null>(null);

  useEffect(() => {
    const trimmed = tokenFromQuery.trim();
    if (!trimmed) {
      setCheckingInvite(false);
      return;
    }

    let active = true;
    setToken(trimmed);
    setCheckingInvite(true);
    setInvalidInviteMessage(null);

    void fetch(
      `${getApiBaseUrl()}/auth/invitations/preview?token=${encodeURIComponent(trimmed)}`,
      {
        headers: { "X-Correlation-ID": createCorrelationId() },
      }
    )
      .then(async (res) => {
        const payload = await res.json().catch(() => ({}));
        if (!active) return;
        if (!res.ok) {
          setPreview(null);
          setInvalidInviteMessage(
            payload.message || "This invitation link is invalid, expired, or has already been used."
          );
        } else {
          setPreview(payload as InvitePreview);
          setInvalidInviteMessage(null);
        }
      })
      .catch(() => {
        if (active) {
          setInvalidInviteMessage("Unable to verify invitation link. Please try again.");
        }
      })
      .finally(() => {
        if (active) setCheckingInvite(false);
      });

    return () => {
      active = false;
    };
  }, [tokenFromQuery]);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);

    const trimmedToken = token.trim();
    if (!trimmedToken) {
      setError("Invitation token is required.");
      return;
    }

    if (password.length < 12) {
      setError("Password must be at least 12 characters long.");
      return;
    }

    if (password !== confirmPassword) {
      setError("Passwords do not match.");
      return;
    }

    setSubmitting(true);
    try {
      const response = await fetch(`${getApiBaseUrl()}/auth/invitations/accept`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Correlation-ID": createCorrelationId(),
        },
        body: JSON.stringify({
          token: trimmedToken,
          fullName: fullName.trim() || undefined,
          password,
        }),
      });

      const payload = await response.json().catch(() => ({}));
      if (!response.ok) {
        throw new Error(
          payload.message || `Could not accept invitation (${response.status}).`
        );
      }

      setActivatedResult(payload as AcceptedInviteResponse);
      setPassword("");
      setConfirmPassword("");
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to accept invitation.");
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <main className="flex min-h-screen items-center justify-center bg-gray-50 px-4 py-12">
      <div className="w-full max-w-lg rounded-xl border border-gray-200 bg-white p-8 shadow-sm">
        <div className="mb-6">
          <h1 className="text-xl font-semibold text-gray-900">
            Accept Account Invitation
          </h1>
          <p className="mt-1 text-xs text-gray-500">
            Set your profile details, choose a strong password (12+ characters), and enroll TOTP MFA.
          </p>
        </div>

        {checkingInvite ? (
          <p className="py-6 text-center text-sm text-gray-600">
            Verifying invitation link...
          </p>
        ) : invalidInviteMessage && !activatedResult ? (
          <div className="space-y-4">
            <div className="rounded-lg border border-red-200 bg-red-50 p-4 text-sm text-red-900">
              <p className="font-semibold">Invitation Unavailable</p>
              <p className="mt-1 text-xs">{invalidInviteMessage}</p>
            </div>
            <div className="flex justify-end">
              <Link
                href="/login"
                className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700"
              >
                Go to Sign In
              </Link>
            </div>
          </div>
        ) : activatedResult ? (
          <div className="space-y-4">
            <div className="rounded-lg border border-green-200 bg-green-50 p-4 text-sm text-green-900">
              <p className="font-semibold">Account Activated</p>
              <p className="mt-1 text-xs">
                Role: <span className="font-mono">{activatedResult.role}</span>
                {preview?.organizationName ? ` · ${preview.organizationName}` : ""}
              </p>
            </div>

            <div>
              <label className="block text-xs font-medium text-gray-500">
                Registered Email (Fixed)
              </label>
              <input
                type="email"
                value={activatedResult.email}
                readOnly
                disabled
                className="mt-1 block w-full cursor-not-allowed rounded-lg border border-gray-200 bg-gray-100 px-3 py-2 text-sm text-gray-500"
              />
            </div>

            <div className="rounded-lg border border-amber-200 bg-amber-50 p-4 text-xs text-amber-950 space-y-3">
              <p className="font-semibold">
                Scan QR Code in Your Authenticator App Before Signing In
              </p>
              <p>
                Scan this QR code with Google Authenticator, Authy, or Microsoft Authenticator. If you
                cannot scan the QR code, enter the secret key manually.
              </p>

              <div className="flex flex-col items-center justify-center py-1">
                {activatedResult.otpauthUri ? (
                  <div className="rounded-lg border border-amber-200 bg-white p-3">
                    <QRCodeSVG
                      value={activatedResult.otpauthUri}
                      size={184}
                      level="M"
                      bgColor="#ffffff"
                      fgColor="#111827"
                    />
                  </div>
                ) : (
                  <div className="rounded-lg border border-amber-200 bg-white px-4 py-3 text-xs text-gray-500">
                    QR code unavailable — use the manual secret key below.
                  </div>
                )}
              </div>

              <div>
                <span className="block font-medium text-amber-900">Manual TOTP Secret Key:</span>
                <code className="mt-1 block select-all rounded border border-amber-200 bg-white px-2.5 py-1.5 font-mono text-xs text-gray-900">
                  {activatedResult.totpSecret}
                </code>
              </div>
            </div>

            <div className="flex justify-end">
              <Link
                href="/login"
                className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700"
              >
                Continue to Sign In
              </Link>
            </div>
          </div>
        ) : (
          <form onSubmit={handleSubmit} className="space-y-4">
            {preview ? (
              <div className="space-y-3">
                <div>
                  <label htmlFor="invitedEmail" className="block text-xs font-medium text-gray-500">
                    Invited Email
                  </label>
                  <input
                    id="invitedEmail"
                    type="email"
                    value={preview.email}
                    readOnly
                    disabled
                    className="mt-1 block w-full cursor-not-allowed rounded-lg border border-gray-200 bg-gray-100 px-3 py-2 text-sm text-gray-500"
                  />
                </div>
                <p className="text-xs text-gray-500">
                  Organization: <span className="font-medium text-gray-700">{preview.organizationName}</span> · Role:{" "}
                  <span className="font-mono text-gray-700">{preview.roleCode}</span>
                </p>
              </div>
            ) : (
              <div>
                <label htmlFor="inviteToken" className="block text-xs font-medium text-gray-700">
                  Invitation Token
                </label>
                <input
                  id="inviteToken"
                  type="text"
                  required
                  value={token}
                  onChange={(e) => setToken(e.target.value)}
                  placeholder="Paste invitation token or open invite link"
                  className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-900 focus:border-blue-600 focus:outline-none"
                />
              </div>
            )}

            <div>
              <label htmlFor="fullName" className="block text-xs font-medium text-gray-700">
                Full Name
              </label>
              <input
                id="fullName"
                type="text"
                value={fullName}
                onChange={(e) => setFullName(e.target.value)}
                placeholder="Your full name"
                className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-900 focus:border-blue-600 focus:outline-none"
              />
            </div>

            <div>
              <label htmlFor="password" className="block text-xs font-medium text-gray-700">
                Password (minimum 12 characters)
              </label>
              <input
                id="password"
                type="password"
                required
                minLength={12}
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-900 focus:border-blue-600 focus:outline-none"
              />
            </div>

            <div>
              <label htmlFor="confirmPassword" className="block text-xs font-medium text-gray-700">
                Confirm Password
              </label>
              <input
                id="confirmPassword"
                type="password"
                required
                minLength={12}
                value={confirmPassword}
                onChange={(e) => setConfirmPassword(e.target.value)}
                className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-900 focus:border-blue-600 focus:outline-none"
              />
            </div>

            {error && (
              <p role="alert" className="text-xs font-medium text-red-600">
                {error}
              </p>
            )}

            <div className="flex items-center justify-between pt-2">
              <Link href="/login" className="text-xs font-medium text-gray-600 hover:underline">
                Back to Sign In
              </Link>
              <button
                type="submit"
                disabled={submitting}
                className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
              >
                {submitting ? "Activating..." : "Activate Account & Setup MFA"}
              </button>
            </div>
          </form>
        )}
      </div>
    </main>
  );
}

export default function AcceptInvitePage() {
  return (
    <Suspense
      fallback={
        <main className="flex min-h-screen items-center justify-center bg-gray-50 px-4">
          <p className="text-sm text-gray-600">Loading invitation...</p>
        </main>
      }
    >
      <AcceptInviteForm />
    </Suspense>
  );
}