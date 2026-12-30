"use client";

import { ChangeEvent, FormEvent, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import Link from "next/link";
import { createCorrelationId, getApiBaseUrl } from "../services/api";
import { ShareModal, type ShareScope } from "@/components/ShareModal";

type ActiveTab = "owned" | "shared";
type DocumentClassification = "GENERAL" | "CONFIDENTIAL";

interface ProjectItem {
  id: string;
  name: string;
  status?: string;
  organizationName?: string;
  documentCount?: number;
}

interface DocumentItem {
  id: string;
  projectId?: string;
  projectName?: string;
  relativePath?: string;
  originalFilename?: string;
  title?: string;
  name?: string;
  fileName?: string;
  classification?: string;
  status?: string;
  size?: number;
  sizeBytes?: number;
  contentType?: string;
  createdAt?: string;
  ownerName?: string;
  ownerEmail?: string;
  sharedBy?: string;
  permission?: string;
  sharedWithCurrentUser?: boolean;
}

interface SubfolderEntry {
  name: string;
  fullPath: string;
  fileCount: number;
  totalBytes: number;
  latestCreatedAt?: string;
  documents: DocumentItem[];
}

interface CurrentUser {
  userId: string;
  username: string;
  email: string;
  organizationId?: string;
  roles?: string[];
}

const CLASSIFICATION_POLICY: Record<
  DocumentClassification,
  { label: string; requiredApprovals: number; description: string }
> = {
  GENERAL: {
    label: "GENERAL (1 approval)",
    requiredApprovals: 1,
    description: "Requires 1 approval before sharing/publishing.",
  },
  CONFIDENTIAL: {
    label: "CONFIDENTIAL (2 approvals)",
    requiredApprovals: 2,
    description:
      "Requires 2 approvals (distinct approvers, separation of duties) before sharing/publishing.",
  },
};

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

function formatDate(iso?: string): string {
  if (!iso) return "—";
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return "—";
  return parsed.toLocaleString(undefined, {
    year: "numeric",
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
  });
}

function normalizeDocPath(doc: DocumentItem): string {
  const raw =
    doc.relativePath ||
    doc.fileName ||
    doc.originalFilename ||
    doc.name ||
    doc.title ||
    `document-${doc.id}`;
  return raw
    .trim()
    .replace(/\\/g, "/")
    .replace(/^\/+|\/+$/g, "");
}

function getDocSize(doc: DocumentItem): number | undefined {
  if (typeof doc.size === "number") return doc.size;
  if (typeof doc.sizeBytes === "number") return doc.sizeBytes;
  return undefined;
}

export default function HomePage() {
  const router = useRouter();
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const folderInputRef = useRef<HTMLInputElement | null>(null);

  const [currentUser, setCurrentUser] = useState<CurrentUser | null>(null);
  const [projects, setProjects] = useState<ProjectItem[]>([]);
  const [selectedProjectId, setSelectedProjectId] = useState<string>("");

  const [showNewProjectModal, setShowNewProjectModal] = useState(false);
  const [newProjectName, setNewProjectName] = useState("");
  const [creatingProject, setCreatingProject] = useState(false);

  const [activeTab, setActiveTab] = useState<ActiveTab>("owned");
  const [currentFolderPath, setCurrentFolderPath] = useState<string[]>([]);
  const [ownedDocuments, setOwnedDocuments] = useState<DocumentItem[]>([]);
  const [sharedDocuments, setSharedDocuments] = useState<DocumentItem[]>([]);

  const [uploadProjectId, setUploadProjectId] = useState<string>("");
  const [classification, setClassification] = useState<DocumentClassification>("GENERAL");
  const [selectedFiles, setSelectedFiles] = useState<File[]>([]);
  const [uploading, setUploading] = useState(false);
  const [deletingIds, setDeletingIds] = useState<Record<string, boolean>>({});

  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [authorized, setAuthorized] = useState(false);

  const [shareTarget, setShareTarget] = useState<{
    scopeType: ShareScope;
    projectId?: string;
    folderPath?: string;
    documentId?: string;
    targetLabel: string;
  } | null>(null);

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
          organizationId: meData.organizationId ? String(meData.organizationId) : undefined,
          roles: Array.isArray(meData.roles) ? meData.roles.map(String) : [],
        });
      }

      const [projectsResponse, docsResponse] = await Promise.all([
        fetch(`${getApiBaseUrl()}/projects`, {
          headers: {
            "X-Correlation-ID": createCorrelationId(),
          },
          credentials: "include",
        }).catch(() => null),
        fetch(`${getApiBaseUrl()}/documents`, {
          headers: {
            "X-Correlation-ID": createCorrelationId(),
          },
          credentials: "include",
        }),
      ]);

      if (docsResponse.status === 401 || projectsResponse?.status === 401) {
        router.replace("/login");
        return;
      }

      if (projectsResponse && projectsResponse.ok) {
        const projPayload = await projectsResponse.json();
        const loadedProjects: ProjectItem[] = Array.isArray(projPayload)
          ? projPayload
          : Array.isArray(projPayload?.projects)
            ? projPayload.projects
            : [];
        setProjects(loadedProjects);
        if (loadedProjects.length > 0) {
          setUploadProjectId((prev) => prev || loadedProjects[0].id);
          setSelectedProjectId((prev) => prev || loadedProjects[0].id);
        }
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
    setProjects([]);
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

  async function handleCreateProject(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const trimmedName = newProjectName.trim();
    if (!trimmedName) {
      setError("Project name is required.");
      return;
    }

    setCreatingProject(true);
    setError(null);
    setStatusMessage(null);

    try {
      const response = await fetch(`${getApiBaseUrl()}/projects`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Correlation-ID": createCorrelationId(),
        },
        credentials: "include",
        body: JSON.stringify({
          name: trimmedName,
        }),
      });

      if (response.status === 401) {
        router.replace("/login");
        return;
      }

      if (!response.ok) {
        const errData = await response.json().catch(() => ({}));
        throw new Error(
          errData.message ||
            `Could not create project (${response.status}). Ensure /api/v1/projects is enabled.`
        );
      }

      const created: ProjectItem = await response.json();
      setProjects((prev) => [created, ...prev]);
      setSelectedProjectId(created.id);
      setUploadProjectId(created.id);
      setCurrentFolderPath([]);
      setNewProjectName("");
      setShowNewProjectModal(false);
      setStatusMessage(`Project "${created.name}" created.`);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not create project.");
    } finally {
      setCreatingProject(false);
    }
  }

  function handleSelectionChange(event: ChangeEvent<HTMLInputElement>) {
    const files = event.target.files ? Array.from(event.target.files) : [];
    setSelectedFiles(files);
    setStatusMessage(null);
    setError(null);
    event.target.value = "";
  }

  async function handleUpload(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();

    const targetProjectId = uploadProjectId || selectedProjectId;
    if (!targetProjectId) {
      setError("A project must be selected before uploading any file or folder.");
      return;
    }

    if (selectedFiles.length === 0) {
      setError("Please select a file or folder to upload.");
      return;
    }

    setUploading(true);
    setError(null);
    setStatusMessage(null);

    try {
      let uploadedCount = 0;

      for (const file of selectedFiles) {
        const relativePath =
          file.webkitRelativePath && file.webkitRelativePath.trim().length > 0
            ? file.webkitRelativePath
            : file.name;

        const formData = new FormData();
        formData.append("file", file);
        formData.append("projectId", targetProjectId);
        formData.append("relativePath", relativePath);
        formData.append("classification", classification);
        formData.append(
          "requiredApprovals",
          String(CLASSIFICATION_POLICY[classification].requiredApprovals)
        );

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
          throw new Error(
            errData.message || `Failed to upload "${relativePath}" (${response.status})`
          );
        }

        uploadedCount += 1;
      }

      const targetProjectName =
        projects.find((p) => p.id === targetProjectId)?.name || "selected project";

      setSelectedFiles([]);
      setStatusMessage(
        `Uploaded ${uploadedCount} item${uploadedCount > 1 ? "s" : ""} into project "${targetProjectName}" as ${classification} (${
          CLASSIFICATION_POLICY[classification].requiredApprovals
        } approval${CLASSIFICATION_POLICY[classification].requiredApprovals > 1 ? "s" : ""} required before sharing).`
      );
      setActiveTab("owned");
      await loadWorkspace();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not complete upload.");
    } finally {
      setUploading(false);
    }
  }

  async function handleDownload(doc: DocumentItem) {
    setError(null);
    try {
      const response = await fetch(
        `${getApiBaseUrl()}/documents/${encodeURIComponent(doc.id)}/download`,
        {
          headers: {
            "X-Correlation-ID": createCorrelationId(),
          },
          credentials: "include",
        }
      );

      if (response.status === 401) {
        router.replace("/login");
        return;
      }

      if (!response.ok) {
        throw new Error(`Download failed (${response.status})`);
      }

      const blob = await response.blob();
      const fileName =
        doc.fileName ||
        doc.originalFilename ||
        doc.name ||
        doc.title ||
        `document-${doc.id}`;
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

  async function handleDeleteDocument(doc: DocumentItem, displayName: string) {
    if (!window.confirm(`Delete "${displayName}"? This cannot be undone.`)) {
      return;
    }

    setError(null);
    setStatusMessage(null);
    setDeletingIds((prev) => ({ ...prev, [doc.id]: true }));

    try {
      const response = await fetch(
        `${getApiBaseUrl()}/documents/${encodeURIComponent(doc.id)}`,
        {
          method: "DELETE",
          headers: {
            "X-Correlation-ID": createCorrelationId(),
          },
          credentials: "include",
        }
      );

      if (response.status === 401) {
        router.replace("/login");
        return;
      }

      if (!response.ok) {
        const errData = await response.json().catch(() => ({}));
        throw new Error(errData.message || `Delete failed (${response.status})`);
      }

      setStatusMessage(`Deleted "${displayName}".`);
      await loadWorkspace();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not delete file.");
    } finally {
      setDeletingIds((prev) => {
        const next = { ...prev };
        delete next[doc.id];
        return next;
      });
    }
  }

  async function handleDeleteFolder(folder: SubfolderEntry) {
    if (
      !window.confirm(
        `Delete folder "${folder.name}" and all ${folder.fileCount} file(s) inside it? This cannot be undone.`
      )
    ) {
      return;
    }

    setError(null);
    setStatusMessage(null);
    setDeletingIds((prev) => ({ ...prev, [folder.fullPath]: true }));

    try {
      for (const doc of folder.documents) {
        const response = await fetch(
          `${getApiBaseUrl()}/documents/${encodeURIComponent(doc.id)}`,
          {
            method: "DELETE",
            headers: {
              "X-Correlation-ID": createCorrelationId(),
            },
            credentials: "include",
          }
        );

        if (response.status === 401) {
          router.replace("/login");
          return;
        }

        if (!response.ok) {
          const errData = await response.json().catch(() => ({}));
          throw new Error(
            errData.message || `Failed to delete "${normalizeDocPath(doc)}" (${response.status})`
          );
        }
      }

      setStatusMessage(
        `Deleted folder "${folder.name}" (${folder.fileCount} file${folder.fileCount === 1 ? "" : "s"}).`
      );
      await loadWorkspace();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not delete folder.");
    } finally {
      setDeletingIds((prev) => {
        const next = { ...prev };
        delete next[folder.fullPath];
        return next;
      });
    }
  }

  const filteredOwned = useMemo(() => {
    if (!selectedProjectId) return [];
    return ownedDocuments.filter((d) => d.projectId === selectedProjectId);
  }, [ownedDocuments, selectedProjectId]);

  const filteredShared = useMemo(() => {
    if (!selectedProjectId) return [];
    return sharedDocuments.filter((d) => d.projectId === selectedProjectId);
  }, [sharedDocuments, selectedProjectId]);

  const tabDocuments = activeTab === "owned" ? filteredOwned : filteredShared;

  const { subfolders, directFiles } = useMemo(() => {
    const prefixSegments = currentFolderPath;
    const prefixString = prefixSegments.length > 0 ? `${prefixSegments.join("/")}/` : "";

    const folderMap = new Map<string, SubfolderEntry>();
    const filesHere: Array<{ doc: DocumentItem; itemName: string }> = [];

    for (const doc of tabDocuments) {
      const fullPath = normalizeDocPath(doc);
      if (prefixString && !fullPath.startsWith(prefixString)) {
        continue;
      }

      const remainder = prefixString ? fullPath.slice(prefixString.length) : fullPath;
      if (!remainder) continue;

      const slashIndex = remainder.indexOf("/");
      if (slashIndex === -1) {
        filesHere.push({ doc, itemName: remainder });
      } else {
        const folderName = remainder.slice(0, slashIndex);
        const childFullPath = prefixString ? `${prefixString}${folderName}` : folderName;
        const existing = folderMap.get(folderName);
        const docSize = getDocSize(doc) ?? 0;

        if (existing) {
          existing.fileCount += 1;
          existing.totalBytes += docSize;
          existing.documents.push(doc);
          if (
            doc.createdAt &&
            (!existing.latestCreatedAt || doc.createdAt > existing.latestCreatedAt)
          ) {
            existing.latestCreatedAt = doc.createdAt;
          }
        } else {
          folderMap.set(folderName, {
            name: folderName,
            fullPath: childFullPath,
            fileCount: 1,
            totalBytes: docSize,
            latestCreatedAt: doc.createdAt,
            documents: [doc],
          });
        }
      }
    }

    const sortedFolders = Array.from(folderMap.values()).sort((a, b) =>
      a.name.localeCompare(b.name)
    );
    const sortedFiles = filesHere.sort((a, b) => a.itemName.localeCompare(b.itemName));

    return { subfolders: sortedFolders, directFiles: sortedFiles };
  }, [tabDocuments, currentFolderPath]);

  if (loading || !authorized) {
    return (
      <main className="flex min-h-screen items-center justify-center bg-gray-50 px-4">
        <p className="text-sm text-gray-600">Checking session...</p>
      </main>
    );
  }

  const activeProject = projects.find((p) => p.id === selectedProjectId);
  const uploadTargetProject = projects.find((p) => p.id === (uploadProjectId || selectedProjectId));
  const activePolicy = CLASSIFICATION_POLICY[classification];
  const hasProjects = projects.length > 0;
  const totalExplorerRows = subfolders.length + directFiles.length;
  const canApprove =
    currentUser?.roles?.includes("APPROVER") ||
    currentUser?.roles?.includes("INTERNAL_ADMIN") ||
    currentUser?.roles?.includes("SUPER_ADMIN");

  return (
    <div className="min-h-screen bg-gray-50 text-gray-900">
      <header className="border-b border-gray-200 bg-white">
        <div className="mx-auto flex max-w-7xl items-center justify-between px-6 py-4">
          <div>
            <h1 className="text-lg font-semibold text-gray-900">
              Secure File Sharing Portal
            </h1>
            <p className="text-xs text-gray-500">
              Project-scoped workspaces and permission-driven document exchange
            </p>
          </div>
          <div className="flex items-center gap-4">
            {currentUser?.roles?.includes("INTERNAL_ADMIN") || currentUser?.roles?.includes("SUPER_ADMIN") ? (
            <Link
              href="/admin/onboarding"
              className="rounded-lg border border-indigo-200 bg-indigo-50 px-3 py-1.5 text-sm font-medium text-indigo-700 hover:bg-indigo-100"
            >
              Admin Console
            </Link>
              ) : currentUser?.roles?.includes("APPROVER") ? (
                <Link
                  href="/admin/approvals"
                  className="rounded-lg border border-blue-200 bg-blue-50 px-3 py-1.5 text-sm font-medium text-blue-700 hover:bg-blue-100"
                >
                  Approvals
                </Link>
              ) : null}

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

      <div className="mx-auto grid max-w-7xl grid-cols-1 gap-6 px-6 py-8 lg:grid-cols-12">
        {/* Left Sidebar: Projects */}
        <aside className="space-y-4 lg:col-span-3">
          <div className="rounded-xl border border-gray-200 bg-white p-4 shadow-sm">
            <div className="flex items-center justify-between">
              <h2 className="text-xs font-semibold uppercase tracking-wider text-gray-500">
                Projects
              </h2>
              <button
                type="button"
                onClick={() => {
                  setError(null);
                  setShowNewProjectModal(true);
                }}
                className="rounded-md bg-blue-600 px-2.5 py-1 text-xs font-medium text-white hover:bg-blue-700"
              >
                + New Project
              </button>
            </div>

            <nav aria-label="Projects" className="mt-3 space-y-1">
              {projects.map((project) => (
                <button
                  key={project.id}
                  type="button"
                  onClick={() => {
                    setSelectedProjectId(project.id);
                    setUploadProjectId(project.id);
                    setCurrentFolderPath([]);
                  }}
                  className={`flex w-full items-center justify-between rounded-lg px-3 py-2 text-left text-sm font-medium transition-colors ${
                    selectedProjectId === project.id
                      ? "bg-blue-50 text-blue-700"
                      : "text-gray-700 hover:bg-gray-100"
                  }`}
                >
                  <span className="truncate">{project.name}</span>
                  {project.status && (
                    <span className="ml-2 shrink-0 text-[10px] uppercase text-gray-400">
                      {project.status}
                    </span>
                  )}
                </button>
              ))}

              {!hasProjects && (
                <p className="px-3 pt-2 text-xs text-gray-500">
                  No projects yet. Create a project first—uploads are only allowed inside a project.
                </p>
              )}
            </nav>
          </div>
        </aside>

        {/* Main Content: Project-Required Upload + Drill-Down Folder Explorer */}
        <main className="space-y-6 lg:col-span-9">
          <section className="rounded-xl border border-gray-200 bg-white p-6 shadow-sm">
            <div>
              <h2 className="text-base font-semibold text-gray-900">
                Upload File or Folder
                {uploadTargetProject ? ` to "${uploadTargetProject.name}"` : ""}
              </h2>
              <p className="mt-0.5 text-xs text-gray-500">
                Uploads are strictly scoped to a project. Pick a folder or file(s) and set classification.
              </p>
            </div>

            {!hasProjects ? (
              <div className="mt-4 rounded-lg border border-amber-200 bg-amber-50 p-4 text-sm text-amber-900">
                You need at least one project before uploading files or folders.{" "}
                <button
                  type="button"
                  onClick={() => setShowNewProjectModal(true)}
                  className="font-semibold underline hover:text-amber-950"
                >
                  Create a project now
                </button>
                .
              </div>
            ) : (
              <form onSubmit={handleUpload} className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-12">
                <div className="sm:col-span-4">
                  <label className="block text-xs font-medium text-gray-600">
                    Target Project (Required)
                  </label>
                  <select
                    required
                    value={uploadProjectId}
                    onChange={(e) => {
                      setUploadProjectId(e.target.value);
                      setSelectedProjectId(e.target.value);
                      setCurrentFolderPath([]);
                    }}
                    className="mt-1 block w-full rounded-lg border border-gray-300 bg-white px-3 py-2 text-sm text-gray-900 focus:border-blue-600 focus:outline-none"
                  >
                    {projects.map((project) => (
                      <option key={project.id} value={project.id}>
                        {project.name}
                      </option>
                    ))}
                  </select>
                </div>

                <div className="sm:col-span-3">
                  <label className="block text-xs font-medium text-gray-600">
                    Classification
                  </label>
                  <select
                    value={classification}
                    onChange={(e) =>
                      setClassification(e.target.value as DocumentClassification)
                    }
                    className="mt-1 block w-full rounded-lg border border-gray-300 bg-white px-3 py-2 text-sm text-gray-900 focus:border-blue-600 focus:outline-none"
                  >
                    <option value="GENERAL">{CLASSIFICATION_POLICY.GENERAL.label}</option>
                    <option value="CONFIDENTIAL">
                      {CLASSIFICATION_POLICY.CONFIDENTIAL.label}
                    </option>
                  </select>
                </div>

                <div className="sm:col-span-5">
                  <label className="block text-xs font-medium text-gray-600">
                    Select Files or Folder
                  </label>
                  <div className="mt-1 flex flex-wrap items-center gap-2">
                    <input
                      ref={fileInputRef}
                      type="file"
                      multiple
                      onChange={handleSelectionChange}
                      className="hidden"
                    />
                    <input
                      ref={folderInputRef}
                      type="file"
                      multiple
                      webkitdirectory=""
                      {...{ directory: "" }}
                      onChange={handleSelectionChange}
                      className="hidden"
                    />
                    <button
                      type="button"
                      onClick={() => fileInputRef.current?.click()}
                      className="rounded-lg border border-gray-300 bg-white px-3 py-2 text-xs font-medium text-gray-700 hover:bg-gray-50"
                    >
                      Choose Files
                    </button>
                    <button
                      type="button"
                      onClick={() => folderInputRef.current?.click()}
                      className="rounded-lg border border-gray-300 bg-white px-3 py-2 text-xs font-medium text-gray-700 hover:bg-gray-50"
                    >
                      Choose Folder
                    </button>
                    <button
                      type="submit"
                      disabled={
                        uploading ||
                        selectedFiles.length === 0 ||
                        !(uploadProjectId || selectedProjectId)
                      }
                      className="shrink-0 rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
                    >
                      {uploading ? "Uploading..." : "Upload"}
                    </button>
                  </div>
                </div>
              </form>
            )}

            {selectedFiles.length > 0 && (
              <p className="mt-2 text-xs text-gray-600">
                Selected {selectedFiles.length} file{selectedFiles.length > 1 ? "s" : ""} (e.g.{" "}
                <span className="font-mono">
                  {selectedFiles[0].webkitRelativePath || selectedFiles[0].name}
                </span>
                ).
              </p>
            )}

            <p className="mt-2.5 text-xs text-gray-600">
              <span className="font-medium text-gray-800">
                {activePolicy.requiredApprovals} approval
                {activePolicy.requiredApprovals > 1 ? "s" : ""} required:
              </span>{" "}
              {activePolicy.description}
            </p>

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
                  onClick={() => {
                    setActiveTab("owned");
                    setCurrentFolderPath([]);
                  }}
                  className={`border-b-2 pb-3 text-sm font-medium transition-colors ${
                    activeTab === "owned"
                      ? "border-blue-600 text-blue-600"
                      : "border-transparent text-gray-500 hover:text-gray-800"
                  }`}
                >
                  My Uploaded Files ({filteredOwned.length})
                </button>

                <button
                  type="button"
                  role="tab"
                  aria-selected={activeTab === "shared"}
                  onClick={() => {
                    setActiveTab("shared");
                    setCurrentFolderPath([]);
                  }}
                  className={`border-b-2 pb-3 text-sm font-medium transition-colors ${
                    activeTab === "shared"
                      ? "border-blue-600 text-blue-600"
                      : "border-transparent text-gray-500 hover:text-gray-800"
                  }`}
                >
                  Shared With Me ({filteredShared.length})
                </button>
              </div>

              <div className="mb-2 flex items-center gap-2">
                {activeProject && activeTab === "owned" && (
                  <button
                    type="button"
                    onClick={() =>
                      setShareTarget({
                        scopeType: "PROJECT",
                        projectId: activeProject.id,
                        targetLabel: `${activeProject.name} (entire project)`,
                      })
                    }
                    className="rounded-lg border border-blue-200 bg-blue-50 px-3 py-1.5 text-xs font-medium text-blue-700 hover:bg-blue-100"
                  >
                    Share Project
                  </button>
                )}

                <button
                  type="button"
                  onClick={() => void loadWorkspace()}
                  className="rounded-lg border border-gray-300 bg-white px-3 py-1.5 text-xs font-medium text-gray-700 hover:bg-gray-50"
                >
                  Refresh
                </button>
              </div>
            </div>

            <div className="p-6">
              {!activeProject ? (
                <div className="rounded-lg border border-dashed border-gray-300 bg-gray-50 p-8 text-center">
                  <p className="text-sm font-medium text-gray-800">
                    No project selected.
                  </p>
                  <p className="mt-1 text-xs text-gray-500">
                    Create or select a project on the left to view and upload files or folders.
                  </p>
                </div>
              ) : (
                <>
                  {/* Breadcrumb Bar */}
                  <div className="mb-4 flex flex-wrap items-center justify-between gap-2 rounded-lg border border-gray-200 bg-gray-50 px-3.5 py-2 text-xs">
                    <nav aria-label="Folder breadcrumbs" className="flex flex-wrap items-center gap-1.5">
                      <button
                        type="button"
                        onClick={() => setCurrentFolderPath([])}
                        className={`rounded px-1.5 py-0.5 font-medium ${
                          currentFolderPath.length === 0
                            ? "bg-blue-100 text-blue-800"
                            : "text-gray-700 hover:bg-gray-200"
                        }`}
                      >
                        {activeProject.name} (Root)
                      </button>

                      {currentFolderPath.map((segment, idx) => {
                        const targetPath = currentFolderPath.slice(0, idx + 1);
                        const isLast = idx === currentFolderPath.length - 1;
                        return (
                          <span key={targetPath.join("/")} className="flex items-center gap-1.5">
                            <span className="text-gray-400">/</span>
                            <button
                              type="button"
                              onClick={() => setCurrentFolderPath(targetPath)}
                              className={`rounded px-1.5 py-0.5 font-medium ${
                                isLast
                                  ? "bg-blue-100 text-blue-800"
                                  : "text-gray-700 hover:bg-gray-200"
                              }`}
                            >
                              {segment}
                            </button>
                          </span>
                        );
                      })}
                    </nav>

                    {currentFolderPath.length > 0 && (
                      <button
                        type="button"
                        onClick={() => setCurrentFolderPath((prev) => prev.slice(0, -1))}
                        className="rounded border border-gray-300 bg-white px-2.5 py-1 text-xs font-medium text-gray-700 hover:bg-gray-100"
                      >
                        ↑ Up One Level
                      </button>
                    )}
                  </div>

                  {totalExplorerRows === 0 ? (
                    <div className="rounded-lg border border-dashed border-gray-300 bg-gray-50 p-8 text-center">
                      <p className="text-sm font-medium text-gray-800">
                        {currentFolderPath.length > 0
                          ? `This folder ("${currentFolderPath[currentFolderPath.length - 1]}") is empty.`
                          : activeTab === "owned"
                            ? `No uploaded files in "${activeProject.name}" yet.`
                            : `No shared files in "${activeProject.name}" yet.`}
                      </p>
                      <p className="mt-1 text-xs text-gray-500">
                        {currentFolderPath.length > 0
                          ? "Use the breadcrumb bar above to return to a parent folder."
                          : activeTab === "owned"
                            ? "Upload a file or folder into this project using the form above."
                            : "Only documents explicitly shared with you or permitted under your project access policy appear here."}
                      </p>
                    </div>
                  ) : (
                    <div className="overflow-x-auto">
                      <table className="min-w-full divide-y divide-gray-200 text-left text-sm">
                        <thead>
                          <tr className="text-xs font-medium uppercase tracking-wider text-gray-500">
                            <th className="pb-3 pr-4">Name</th>
                            <th className="pb-3 px-4">Type</th>
                            <th className="pb-3 px-4">Classification</th>
                            <th className="pb-3 px-4">
                              {activeTab === "owned" ? "Size" : "Shared By"}
                            </th>
                            <th className="pb-3 px-4">
                              {activeTab === "owned" ? "Status" : "Permission"}
                            </th>
                            <th className="pb-3 px-4">Date</th>
                            <th className="pb-3 pl-4">Actions</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-gray-100">
                          {/* Subfolders first */}
                          {subfolders.map((folder) => {
                            const isDeletingFolder = Boolean(deletingIds[folder.fullPath]);
                            return (
                              <tr key={folder.fullPath} className="hover:bg-blue-50/40">
                                <td className="py-3 pr-4 font-medium text-gray-900">
                                  <button
                                    type="button"
                                    onClick={() =>
                                      setCurrentFolderPath((prev) => [...prev, folder.name])
                                    }
                                    className="inline-flex items-center gap-2 text-left font-medium text-blue-700 hover:underline"
                                  >
                                    <span aria-hidden="true">📁</span>
                                    <span>{folder.name}</span>
                                  </button>
                                </td>
                                <td className="py-3 px-4 text-xs text-gray-500">
                                  Folder ({folder.fileCount} file{folder.fileCount === 1 ? "" : "s"})
                                </td>
                                <td className="py-3 px-4 text-xs text-gray-400">—</td>
                                <td className="py-3 px-4 text-gray-600">
                                  {activeTab === "owned"
                                    ? formatBytes(folder.totalBytes)
                                    : "Authorized User"}
                                </td>
                                <td className="py-3 px-4 text-xs text-gray-500">FOLDER</td>
                                <td className="py-3 px-4 whitespace-nowrap text-xs text-gray-600">
                                  {formatDate(folder.latestCreatedAt)}
                                </td>
                                <td className="py-3 pl-4 text-right">
                                  <div className="inline-flex items-center gap-2">
                                    <button
                                      type="button"
                                      onClick={() =>
                                        setCurrentFolderPath((prev) => [...prev, folder.name])
                                      }
                                      className="rounded-md border border-blue-200 bg-blue-50 px-2.5 py-1 text-xs font-medium text-blue-700 hover:bg-blue-100"
                                    >
                                      Open
                                    </button>
                                    {activeTab === "owned" && (
                                      <>
                                        <button
                                          type="button"
                                          onClick={() =>
                                            setShareTarget({
                                              scopeType: "FOLDER",
                                              projectId: activeProject.id,
                                              folderPath: folder.fullPath,
                                              targetLabel: `${folder.fullPath} (folder, ${folder.fileCount} file${folder.fileCount === 1 ? "" : "s"})`,
                                            })
                                          }
                                          className="rounded-md border border-blue-200 bg-blue-50 px-2.5 py-1 text-xs font-medium text-blue-700 hover:bg-blue-100"
                                        >
                                          Share
                                        </button>
                                        <button
                                          type="button"
                                          disabled={isDeletingFolder}
                                          onClick={() => void handleDeleteFolder(folder)}
                                          className="rounded-md border border-red-200 bg-red-50 px-2.5 py-1 text-xs font-medium text-red-700 hover:bg-red-100 disabled:opacity-50"
                                        >
                                          {isDeletingFolder ? "Deleting..." : "Delete"}
                                        </button>
                                      </>
                                    )}
                                  </div>
                                </td>
                              </tr>
                            );
                          })}

                          {/* Files inside current folder */}
                          {directFiles.map(({ doc, itemName }) => {
                            const docClass = (doc.classification || "GENERAL").toUpperCase();
                            const isDeletingFile = Boolean(deletingIds[doc.id]);
                            return (
                              <tr key={doc.id} className="hover:bg-gray-50">
                                <td className="py-3 pr-4 font-medium text-gray-900">
                                  <span className="inline-flex items-center gap-2">
                                    <span aria-hidden="true">📄</span>
                                    <span>{itemName}</span>
                                  </span>
                                </td>
                                <td className="py-3 px-4 text-xs text-gray-500">File</td>
                                <td className="py-3 px-4">
                                  <span
                                    className={`rounded-md px-2 py-0.5 text-xs font-medium ${
                                      docClass === "CONFIDENTIAL"
                                        ? "bg-amber-50 text-amber-800 ring-1 ring-inset ring-amber-600/20"
                                        : "bg-gray-100 text-gray-700"
                                    }`}
                                  >
                                    {docClass}
                                  </span>
                                </td>
                                <td className="py-3 px-4 text-gray-600">
                                  {activeTab === "owned"
                                    ? formatBytes(getDocSize(doc))
                                    : doc.sharedBy ||
                                      doc.ownerName ||
                                      doc.ownerEmail ||
                                      "Authorized User"}
                                </td>
                                <td className="py-3 px-4 text-gray-600">
                                  {activeTab === "owned"
                                    ? doc.status || "AVAILABLE"
                                    : doc.permission || "VIEW_DOWNLOAD"}
                                </td>
                                <td className="py-3 px-4 whitespace-nowrap text-xs text-gray-600">
                                  {formatDate(doc.createdAt)}
                                </td>
                                <td className="py-3 pl-4 text-right">
                                  <div className="inline-flex items-center gap-2">
                                    <button
                                      type="button"
                                      onClick={() => void handleDownload(doc)}
                                      className="rounded-md border border-gray-300 bg-white px-2.5 py-1 text-xs font-medium text-gray-700 hover:bg-gray-100"
                                    >
                                      Download
                                    </button>
                                    {activeTab === "owned" && (
                                      <>
                                        <button
                                          type="button"
                                          onClick={() =>
                                            setShareTarget({
                                              scopeType: "DOCUMENT",
                                              projectId: doc.projectId || activeProject.id,
                                              documentId: doc.id,
                                              targetLabel: `${itemName} (${docClass})`,
                                            })
                                          }
                                          className="rounded-md border border-blue-200 bg-blue-50 px-2.5 py-1 text-xs font-medium text-blue-700 hover:bg-blue-100"
                                        >
                                          Share
                                        </button>
                                        <button
                                          type="button"
                                          disabled={isDeletingFile}
                                          onClick={() =>
                                            void handleDeleteDocument(doc, itemName)
                                          }
                                          className="rounded-md border border-red-200 bg-red-50 px-2.5 py-1 text-xs font-medium text-red-700 hover:bg-red-100 disabled:opacity-50"
                                        >
                                          {isDeletingFile ? "Deleting..." : "Delete"}
                                        </button>
                                      </>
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
                </>
              )}
            </div>
          </section>
        </main>
      </div>

      {/* Create Project Modal */}
      {showNewProjectModal && (
        <div
          role="dialog"
          aria-modal="true"
          aria-labelledby="new-project-title"
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 px-4"
        >
          <div className="w-full max-w-md rounded-xl border border-gray-200 bg-white p-6 shadow-lg">
            <h3 id="new-project-title" className="text-lg font-semibold text-gray-900">
              Create Project
            </h3>
            <p className="mt-1 text-sm text-gray-600">
              Create an organization-scoped project container for uploading and sharing files or folders.
            </p>

            <form onSubmit={handleCreateProject} className="mt-4 space-y-4">
              <div>
                <label
                  htmlFor="projectName"
                  className="block text-sm font-medium text-gray-700"
                >
                  Project Name
                </label>
                <input
                  id="projectName"
                  type="text"
                  required
                  value={newProjectName}
                  onChange={(e) => setNewProjectName(e.target.value)}
                  placeholder=""
                  className="mt-1 block w-full rounded-lg border border-gray-300 px-3 py-2 text-sm text-gray-900 focus:border-blue-600 focus:outline-none"
                />
              </div>

              <div className="flex justify-end gap-2">
                <button
                  type="button"
                  onClick={() => setShowNewProjectModal(false)}
                  className="rounded-lg border border-gray-300 bg-white px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-50"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={creatingProject || !newProjectName.trim()}
                  className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
                >
                  {creatingProject ? "Creating..." : "Create"}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Share Modal (PROJECT / FOLDER / DOCUMENT) */}
      {shareTarget && (
        <ShareModal
          isOpen={true}
          onClose={() => setShareTarget(null)}
          scopeType={shareTarget.scopeType}
          projectId={shareTarget.projectId}
          folderPath={shareTarget.folderPath}
          documentId={shareTarget.documentId}
          targetLabel={shareTarget.targetLabel}
          onSuccess={() => {
            setStatusMessage(
              `Share request for "${shareTarget.targetLabel}" submitted for approval.`
            );
            setShareTarget(null);
            void loadWorkspace();
          }}
        />
      )}
    </div>
  );
}