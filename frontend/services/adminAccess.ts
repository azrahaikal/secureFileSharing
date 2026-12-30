export type AdminRole = "SUPER_ADMIN" | "INTERNAL_ADMIN" | "APPROVER";

export interface TenantQuotaItem {
  organizationId: string;
  name: string;
  type: "INTERNAL" | "CUSTOMER" | "VENDOR";
  status: "ACTIVE" | "INACTIVE" | string;
  storageQuotaBytes: number | null; // null = unlimited
  storageUsedBytes: number;
  utilizationPercent: number | null;
}

export function normalizeRoles(raw: unknown): string[] {
  if (!Array.isArray(raw)) return [];
  return raw
    .map((r) => (typeof r === "string" ? r.trim().toUpperCase() : ""))
    .filter(Boolean);
}

export function canAccessAdminPath(roles: string[], path: string): boolean {
  const set = new Set(normalizeRoles(roles));
  if (set.has("SUPER_ADMIN")) return true;

  if (path === "/admin/approvals") {
    return set.has("APPROVER") || set.has("INTERNAL_ADMIN");
  }

  if (path === "/admin/audit-logs" || path === "/admin/tenants") {
    return false; // INTERNAL_ADMIN and APPROVER blocked
  }

  return set.has("INTERNAL_ADMIN");
}

export function formatBytes(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined) return "Unlimited";
  if (bytes <= 0) return "0 B";
  const units = ["B", "KB", "MB", "GB", "TB"];
  const idx = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
  const value = bytes / Math.pow(1024, idx);
  return `${value >= 100 || idx === 0 ? value.toFixed(0) : value.toFixed(2)} ${units[idx]}`;
}