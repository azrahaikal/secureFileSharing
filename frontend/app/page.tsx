"use client";

import { ChangeEvent, FormEvent, useCallback, useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import { createCorrelationId, getApiBaseUrl } from "../services/api";

type ActiveTab = "owned" | "shared";

interface DocumentItem {
  id: string;
  name?: string;
  fileName?: string;
  size?: number;
  contentType?: string;
  createdAt?: string;
  ownerName?: string;
  ownerEmail?: string;
  sharedBy?: string;
  permission?: string;
  sharedWithCurrentUser?: boolean;
}

interface CurrentUser {
  userId: string;
  username: string;
  email: string;
}

function formatBytes(bytes?: number): string {
  if (typeof bytes !== "number" || Number.isNaN(bytes) || bytes < 0) {
    return "—";
  }
  if (bytes === 0) return "0 B";
  const units = ["B", "KB", "MB", "GB"];
  const index = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
  const value = bytes / Math.pow(1024, index);
  return `${value >= 10 || index === 0 ? value.toFixed(0) : value.toFixed(1)} ${units[index]}`;
}

export default function HomePage() {
  const router = useRouter();

  const [currentUser, setCurrentUser] = useState<CurrentUser | null>(null);
  const [activeTab, setActiveTab] = useState<ActiveTab>("owned");
  const [ownedDocuments, setOwnedDocuments] = useState<DocumentItem[]>([]);
  const [sharedDocuments, setSharedDocuments] = useState<DocumentItem[]>([]);

  const [selectedFile, setSelectedFile] = useState<File | null>(null);
  const [uploading, setUploading] = useState(false);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [authorized, setAuthorized] = useState(false);

  const loadWorkspace = useCallback(async () => {
    setError(null);
    try {
      const meResponse = await fetch(`${getApiBaseUrl()}/auth/me`, {
        headers: {
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
      });

      if (meResponse.status === 401) {
        router.replace("/login");
        return;
      }

      if (meResponse.ok) {
        const meData = await meResponse.json();
        setCurrentUser({
          userId: String(meData.userId ?? ""),
          username: String(meData.username || meData.email || "User"),
          email: String(meData.email ?? ""),
        });
      }

      const docsResponse = await fetch(`${getApiBaseUrl()}/documents`, {
        headers: {
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
      });

      if (docsResponse.status === 401) {
        router.replace("/login");
        return;
      }

      if (!docsResponse.ok) {
        throw new Error(`Failed to load documents (${docsResponse.status})`);
      }

      const docsPayload = await docsResponse.json();
      const allDocs: DocumentItem[] = Array.isArray(docsPayload)
        ? docsPayload
        : Array.isArray(docsPayload?.documents)
          ? docsPayload.documents
          : [];

      const owned = allDocs.filter((doc) => !doc.sharedWithCurrentUser && !doc.sharedBy);
      const shared = allDocs.filter((doc) => Boolean(doc.sharedWithCurrentUser || doc.sharedBy));

      setOwnedDocuments(owned);
      setSharedDocuments(shared);
      setAuthorized(true);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not load workspace.");
    } finally {
      setLoading(false);
    }
  }, [router]);

  useEffect(() => {
    void loadWorkspace();
  }, [loadWorkspace]);

  useEffect(() => {
    function handlePageShow(event: PageTransitionEvent) {
      if (event.persisted) {
        setAuthorized(false);
        void loadWorkspace();
      }
    }
    window.addEventListener("pageshow", handlePageShow);
    return () => window.removeEventListener("pageshow", handlePageShow);
  }, [loadWorkspace]);

  async function handleLogout() {
    setAuthorized(false);
    setCurrentUser(null);
    setOwnedDocuments([]);
    setSharedDocuments([]);
    try {
      await fetch(`${getApiBaseUrl()}/auth/logout`, {
        method: "POST",
        headers: {
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
      });
    } finally {
      window.location.replace("/login");
    }
  }

  function handleFileChange(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0] ?? null;
    setSelectedFile(file);
    setStatusMessage(null);
  }

  async function handleUpload(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!selectedFile) {
      setError("Please select a file to upload.");
      return;
    }

    setUploading(true);
    setError(null);
    setStatusMessage(null);

    try {
      const formData = new FormData();
      formData.append("file", selectedFile);

      const response = await fetch(`${getApiBaseUrl()}/documents`, {
        method: "POST",
        headers: {
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
        body: formData,
      });

      if (response.status === 401) {
        router.replace("/login");
        return;
      }

      if (!response.ok) {
        const errData = await response.json().catch(() => ({}));
        throw new Error(errData.message || `Upload failed (${response.status})`);
      }

      setSelectedFile(null);
      setStatusMessage("File uploaded to your workspace.");
      setActiveTab("owned");
      await loadWorkspace();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not upload file.");
    } finally {
      setUploading(false);
    }
  }

  async function handleDownload(doc: DocumentItem) {
    setError(null);
    try {
      const response = await fetch(`${getApiBaseUrl()}/documents/${encodeURIComponent(doc.id)}`, {
        headers: {
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
      });

      if (response.status === 401) {
        router.replace("/login");
        return;
      }

      if (!response.ok) {
        throw new Error(`Download failed (${response.status})`);
      }

      const blob = await response.blob();
      const fileName = doc.fileName || doc.name || `document-${doc.id}`;
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = fileName;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(url);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not download file.");
    }
  }

  if (loading || !authorized) {
    return (
      <main className="flex min-h-screen items-center justify-center bg-gray-50 px-4">
        <p className="text-sm text-gray-600">Checking session...</p>
      </main>
    );
  }

  const visibleDocuments = activeTab === "owned" ? ownedDocuments : sharedDocuments;

  return (
    <div className="min-h-screen bg-gray-50 text-gray-900">
      <header className="border-b border-gray-200 bg-white">
        <div className="mx-auto flex max-w-6xl items-center justify-between px-6 py-4">
          <div>
            <h1 className="text-lg font-semibold text-gray-900">
              Secure File Sharing Portal
            </h1>
            <p className="text-xs text-gray-500">
              Session-protected workspace with permission-scoped document access
            </p>
          </div>

          <div className="flex items-center gap-4">
            <div className="text-right">
              <p className="text-sm font-medium text-gray-900">
                {currentUser?.username || "Signed-in User"}
              </p>
              {currentUser?.email && (
                <p className="text-xs text-gray-500">{currentUser.email}</p>
              )}
            </div>

            <button
              type="button"
              onClick={handleLogout}
              className="rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-sm font-medium text-gray-700 hover:bg-gray-50"
            >
              Sign out
            </button>
          </div>
        </div>
      </header>

      <main className="mx-auto max-w-6xl space-y-6 px-6 py-8">
        <section className="rounded-xl border border-gray-200 bg-white p-6 shadow-sm">
          <h2 className="text-base font-semibold text-gray-900">Upload a Document</h2>
          <p className="mt-1 text-sm text-gray-600">
            Files you upload appear under <span className="font-medium">My Uploaded Files</span> and remain private until explicitly shared or permitted.
          </p>

          <form onSubmit={handleUpload} className="mt-4 flex flex-wrap items-center gap-3">
            <input
              type="file"
              onChange={handleFileChange}
              className="block text-sm text-gray-700 file:mr-4 file:rounded-lg file:border-0 file:bg-blue-50 file:px-4 file:py-2 file:text-sm file:font-medium file:text-blue-700 hover:file:bg-blue-100"
            />
            <button
              type="submit"
              disabled={uploading || !selectedFile}
              className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
            >
              {uploading ? "Uploading..." : "Upload"}
            </button>
          </form>

          {statusMessage && (
            <p role="status" className="mt-3 text-sm text-green-700">
              {statusMessage}
            </p>
          )}
          {error && (
            <p role="alert" className="mt-3 text-sm text-red-600">
              {error}
            </p>
          )}
        </section>

        <section className="rounded-xl border border-gray-200 bg-white shadow-sm">
          <div className="flex flex-wrap items-center justify-between gap-4 border-b border-gray-200 px-6 pt-4">
            <div role="tablist" aria-label="Document views" className="flex gap-6">
              <button
                type="button"
                role="tab"
                aria-selected={activeTab === "owned"}
                onClick={() => setActiveTab("owned")}
                className={`border-b-2 pb-3 text-sm font-medium transition-colors ${
                  activeTab === "owned"
                    ? "border-blue-600 text-blue-600"
                    : "border-transparent text-gray-500 hover:text-gray-800"
                }`}
              >
                My Uploaded Files ({ownedDocuments.length})
              </button>

              <button
                type="button"
                role="tab"
                aria-selected={activeTab === "shared"}
                onClick={() => setActiveTab("shared")}
                className={`border-b-2 pb-3 text-sm font-medium transition-colors ${
                  activeTab === "shared"
                    ? "border-blue-600 text-blue-600"
                    : "border-transparent text-gray-500 hover:text-gray-800"
                }`}
              >
                Shared With Me ({sharedDocuments.length})
              </button>
            </div>

            <button
              type="button"
              onClick={() => void loadWorkspace()}
              className="mb-2 rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs font-medium text-gray-700 hover:bg-gray-50"
            >
              Refresh
            </button>
          </div>

          <div className="p-6">
            {visibleDocuments.length === 0 ? (
              <div className="rounded-lg border border-dashed border-gray-300 bg-gray-50 p-8 text-center">
                <p className="text-sm font-medium text-gray-800">
                  {activeTab === "owned"
                    ? "You haven't uploaded any files yet."
                    : "No shared files available yet."}
                </p>
                <p className="mt-1 text-xs text-gray-500">
                  {activeTab === "owned"
                    ? "Use the upload card above to add your first document."
                    : "Only files explicitly shared with you or permitted by your access policy appear here."}
                </p>
              </div>
            ) : (
              <div className="overflow-x-auto">
                <table className="min-w-full divide-y divide-gray-200 text-left text-sm">
                  <thead>
                    <tr className="text-xs font-medium uppercase tracking-wider text-gray-500">
                      <th className="pb-3 pr-4">File Name</th>
                      <th className="pb-3 px-4">
                        {activeTab === "owned" ? "Size" : "Shared By"}
                      </th>
                      <th className="pb-3 px-4">
                        {activeTab === "owned" ? "Uploaded" : "Access"}
                      </th>
                      <th className="pb-3 pl-4 text-right">Actions</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-gray-100">
                    {visibleDocuments.map((doc) => {
                      const displayName = doc.fileName || doc.name || doc.id;
                      return (
                        <tr key={doc.id} className="hover:bg-gray-50">
                          <td className="py-3.5 pr-4 font-medium text-gray-900">
                            {displayName}
                          </td>
                          <td className="py-3.5 px-4 text-gray-600">
                            {activeTab === "owned"
                              ? formatBytes(doc.size)
                              : doc.sharedBy || doc.ownerName || doc.ownerEmail || "Authorized User"}
                          </td>
                          <td className="py-3.5 px-4 text-gray-600">
                            {activeTab === "owned"
                              ? doc.createdAt
                                ? new Date(doc.createdAt).toLocaleString()
                                : "—"
                              : doc.permission || "Permitted"}
                          </td>
                          <td className="py-3.5 pl-4 text-right">
                            <div className="inline-flex items-center gap-2">
                              <button
                                type="button"
                                onClick={() => void handleDownload(doc)}
                                className="rounded-md border border-gray-300 bg-white px-2.5 py-1 text-xs font-medium text-gray-700 hover:bg-gray-100"
                              >
                                Download
                              </button>
                              {activeTab === "owned" && (
                                <button
                                  type="button"
                                  onClick={() =>
                                    setStatusMessage(
                                      `Access sharing controls for "${displayName}" will connect to your permission policy API.`
                                    )
                                  }
                                  className="rounded-md border border-blue-200 bg-blue-50 px-2.5 py-1 text-xs font-medium text-blue-700 hover:bg-blue-100"
                                >
                                  Share
                                </button>
                              )}
                            </div>
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </section>
      </main>
    </div>
  );
}