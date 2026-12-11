"use client";

import { useEffect, useRef, useState } from "react";

interface DocumentItem {
  id: string;
  title: string;
  originalFilename: string;
  sizeBytes: number;
  mimeType: string | null;
  status: string;
  createdAt: string;
}

const API_BASE_URL =
  process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080/api/v1";

function formatBytes(bytes: number): string {
  if (bytes === 0) return "0 B";
  const units = ["B", "KB", "MB", "GB"];
  const index = Math.min(
    Math.floor(Math.log(bytes) / Math.log(1024)),
    units.length - 1
  );
  const value = bytes / Math.pow(1024, index);
  return `${value.toFixed(index === 0 ? 0 : 1)} ${units[index]}`;
}

export default function FileTransferPage() {
  const [documents, setDocuments] = useState<DocumentItem[]>([]);
  const [selectedFile, setSelectedFile] = useState<File | null>(null);
  const [title, setTitle] = useState("");
  const [loading, setLoading] = useState(true);
  const [uploading, setUploading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [successMessage, setSuccessMessage] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  async function fetchDocuments() {
    setLoading(true);
    setError(null);
    try {
      const response = await fetch(`${API_BASE_URL}/documents`, {
        headers: { "X-Correlation-ID": crypto.randomUUID() },
      });
      if (!response.ok) {
        throw new Error(`Failed to load documents (HTTP ${response.status})`);
      }
      const data: DocumentItem[] = await response.json();
      setDocuments(data);
    } catch (err) {
      setError(
        err instanceof Error ? err.message : "Unable to reach backend API"
      );
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    fetchDocuments();
  }, []);

  async function handleUpload(e: React.FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (!selectedFile) {
      setError("Please select a file first.");
      return;
    }

    setUploading(true);
    setError(null);
    setSuccessMessage(null);

    try {
      const formData = new FormData();
      formData.append("file", selectedFile);
      if (title.trim()) {
        formData.append("title", title.trim());
      }

      const response = await fetch(`${API_BASE_URL}/documents/upload`, {
        method: "POST",
        headers: { "X-Correlation-ID": crypto.randomUUID() },
        body: formData,
      });

      if (!response.ok) {
        const body = await response.json().catch(() => null);
        throw new Error(
          body?.message ?? `Upload failed (HTTP ${response.status})`
        );
      }

      setSuccessMessage(`Uploaded "${selectedFile.name}" successfully.`);
      setSelectedFile(null);
      setTitle("");
      if (fileInputRef.current) {
        fileInputRef.current.value = "";
      }
      await fetchDocuments();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Upload failed");
    } finally {
      setUploading(false);
    }
  }

  return (
    <main className="min-h-screen bg-slate-50 text-slate-900 py-10 px-4">
      <div className="max-w-4xl mx-auto space-y-8">
        <header className="border-b border-slate-200 pb-4">
          <h1 className="text-2xl font-semibold tracking-tight">
            Secure File Sharing Portal
          </h1>
          <p className="text-sm text-slate-600 mt-1">
            Phase 1 MVP — File Upload &amp; Download Transfer
          </p>
        </header>

        {/* Upload Card */}
        <section className="bg-white border border-slate-200 rounded-lg p-6 shadow-sm">
          <h2 className="text-lg font-medium mb-4">Upload Document</h2>
          <form onSubmit={handleUpload} className="space-y-4">
            <div>
              <label
                htmlFor="doc-title"
                className="block text-sm font-medium text-slate-700 mb-1"
              >
                Title (optional)
              </label>
              <input
                id="doc-title"
                type="text"
                value={title}
                onChange={(e) => setTitle(e.target.value)}
                placeholder="Defaults to original filename"
                className="w-full rounded-md border border-slate-300 px-3 py-2 text-sm focus:border-slate-500 focus:outline-none"
              />
            </div>

            <div>
              <label
                htmlFor="doc-file"
                className="block text-sm font-medium text-slate-700 mb-1"
              >
                File (max 500 MB)
              </label>
              <input
                id="doc-file"
                ref={fileInputRef}
                type="file"
                onChange={(e) => setSelectedFile(e.target.files?.[0] ?? null)}
                className="block w-full text-sm text-slate-700 file:mr-4 file:py-2 file:px-4 file:rounded-md file:border-0 file:text-sm file:font-medium file:bg-slate-900 file:text-white hover:file:bg-slate-700"
              />
            </div>

            <div className="flex items-center gap-3">
              <button
                type="submit"
                disabled={uploading || !selectedFile}
                className="rounded-md bg-slate-900 px-4 py-2 text-sm font-medium text-white hover:bg-slate-700 disabled:opacity-50 disabled:cursor-not-allowed"
              >
                {uploading ? "Uploading..." : "Upload File"}
              </button>
              {selectedFile && (
                <span className="text-xs text-slate-500">
                  {selectedFile.name} ({formatBytes(selectedFile.size)})
                </span>
              )}
            </div>
          </form>

          {error && (
            <div className="mt-4 rounded-md bg-red-50 border border-red-200 p-3 text-sm text-red-700">
              {error}
            </div>
          )}
          {successMessage && (
            <div className="mt-4 rounded-md bg-emerald-50 border border-emerald-200 p-3 text-sm text-emerald-700">
              {successMessage}
            </div>
          )}
        </section>

        {/* Document List Card */}
        <section className="bg-white border border-slate-200 rounded-lg p-6 shadow-sm">
          <div className="flex items-center justify-between mb-4">
            <h2 className="text-lg font-medium">Available Documents</h2>
            <button
              type="button"
              onClick={fetchDocuments}
              className="text-sm text-slate-600 hover:text-slate-900 underline"
            >
              Refresh
            </button>
          </div>

          {loading ? (
            <p className="text-sm text-slate-500">Loading documents...</p>
          ) : documents.length === 0 ? (
            <p className="text-sm text-slate-500">
              No files uploaded yet. Upload a document above to test transfer.
            </p>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full text-left border-collapse text-sm">
                <thead>
                  <tr className="border-b border-slate-200 text-slate-600">
                    <th className="py-2 pr-4 font-medium">Title</th>
                    <th className="py-2 pr-4 font-medium">Original File</th>
                    <th className="py-2 pr-4 font-medium">Size</th>
                    <th className="py-2 pr-4 font-medium">Uploaded</th>
                    <th className="py-2 text-right font-medium">Action</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100">
                  {documents.map((doc) => (
                    <tr key={doc.id}>
                      <td className="py-3 pr-4 font-medium text-slate-900">
                        {doc.title}
                      </td>
                      <td className="py-3 pr-4 text-slate-600">
                        {doc.originalFilename}
                      </td>
                      <td className="py-3 pr-4 text-slate-600">
                        {formatBytes(doc.sizeBytes)}
                      </td>
                      <td className="py-3 pr-4 text-slate-600">
                        {new Date(doc.createdAt).toLocaleString()}
                      </td>
                      <td className="py-3 text-right">
                        <a
                          href={`${API_BASE_URL}/documents/${doc.id}/download`}
                          className="inline-block rounded-md border border-slate-300 px-3 py-1.5 text-xs font-medium text-slate-800 hover:bg-slate-100"
                        >
                          Download
                        </a>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>
      </div>
    </main>
  );
}