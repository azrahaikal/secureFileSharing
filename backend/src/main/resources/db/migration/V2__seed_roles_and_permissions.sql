-- V2: Seed System Roles (Section 9.1) and Baseline Permissions

INSERT INTO roles (id, code, name, scope, description) VALUES
    ('11111111-1111-4111-8111-000000000001', 'SUPER_ADMIN',    'Super Admin',    'PLATFORM',     'Highest technical and administrative configuration; restricted use'),
    ('11111111-1111-4111-8111-000000000002', 'SECURITY_ADMIN', 'Security Admin', 'PLATFORM',     'Security policy, monitoring, and access review'),
    ('11111111-1111-4111-8111-000000000003', 'INTERNAL_ADMIN', 'Internal Admin', 'ORGANIZATION', 'Manage accounts, external organizations, and projects'),
    ('11111111-1111-4111-8111-000000000004', 'DOCUMENT_OWNER', 'Document Owner', 'DOCUMENT',     'Manage metadata, recipients, and share requests for owned documents'),
    ('11111111-1111-4111-8111-000000000005', 'INTERNAL_USER',  'Internal User',  'PROJECT',      'Upload, view, or process documents in assigned projects'),
    ('11111111-1111-4111-8111-000000000006', 'APPROVER',       'Approver',       'PROJECT',      'Approve or reject document sharing/publication requests within scope'),
    ('11111111-1111-4111-8111-000000000007', 'CUSTOMER',       'Customer',       'PROJECT',      'Access shared documents and upload to designated areas'),
    ('11111111-1111-4111-8111-000000000008', 'VENDOR',         'Vendor',         'PROJECT',      'Access shared documents and upload to designated areas'),
    ('11111111-1111-4111-8111-000000000009', 'AUDITOR',        'Auditor',        'PLATFORM',     'Read-only access to audit trails and evidence without modifying data')
ON CONFLICT (code) DO NOTHING;

INSERT INTO permissions (id, code, description) VALUES
    ('22222222-2222-4222-8222-000000000001', 'USER_MANAGE',      'Create, update, lock/unlock, and manage user accounts'),
    ('22222222-2222-4222-8222-000000000002', 'ORG_MANAGE',       'Create and manage internal, customer, and vendor organizations'),
    ('22222222-2222-4222-8222-000000000003', 'PROJECT_MANAGE',   'Create and manage projects/workspaces and memberships'),
    ('22222222-2222-4222-8222-000000000004', 'DOCUMENT_UPLOAD',  'Initiate and upload documents within permitted scope'),
    ('22222222-2222-4222-8222-000000000005', 'DOCUMENT_READ',    'View document metadata and allowed content'),
    ('22222222-2222-4222-8222-000000000006', 'DOCUMENT_DOWNLOAD','Download authorized documents after policy and approval checks'),
    ('22222222-2222-4222-8222-000000000007', 'SHARE_REQUEST',    'Request sharing of a document with target recipients'),
    ('22222222-2222-4222-8222-000000000008', 'SHARE_REVOKE',     'Revoke an active or pending document share'),
    ('22222222-2222-4222-8222-000000000009', 'APPROVAL_DECIDE',  'Approve or reject pending document requests'),
    ('22222222-2222-4222-8222-000000000010', 'AUDIT_READ',       'Read audit logs and compliance reports'),
    ('22222222-2222-4222-8222-000000000011', 'SECURITY_MANAGE',  'Manage security policies and review access controls'),
    ('22222222-2222-4222-8222-000000000012', 'SYSTEM_ADMIN',     'Perform platform-level administrative configuration')
ON CONFLICT (code) DO NOTHING;

-- Baseline role -> permission mappings (fine-grained ABAC/scope checks still apply at runtime)
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
JOIN permissions p ON (
    (r.code = 'SUPER_ADMIN' AND p.code IN ('USER_MANAGE', 'ORG_MANAGE', 'PROJECT_MANAGE', 'SECURITY_MANAGE', 'SYSTEM_ADMIN', 'AUDIT_READ'))
    OR (r.code = 'SECURITY_ADMIN' AND p.code IN ('SECURITY_MANAGE', 'AUDIT_READ'))
    OR (r.code = 'INTERNAL_ADMIN' AND p.code IN ('USER_MANAGE', 'ORG_MANAGE', 'PROJECT_MANAGE', 'DOCUMENT_READ', 'AUDIT_READ'))
    OR (r.code = 'DOCUMENT_OWNER' AND p.code IN ('DOCUMENT_UPLOAD', 'DOCUMENT_READ', 'DOCUMENT_DOWNLOAD', 'SHARE_REQUEST', 'SHARE_REVOKE'))
    OR (r.code = 'INTERNAL_USER' AND p.code IN ('DOCUMENT_UPLOAD', 'DOCUMENT_READ', 'DOCUMENT_DOWNLOAD', 'SHARE_REQUEST'))
    OR (r.code = 'APPROVER' AND p.code IN ('DOCUMENT_READ', 'APPROVAL_DECIDE'))
    OR (r.code = 'CUSTOMER' AND p.code IN ('DOCUMENT_UPLOAD', 'DOCUMENT_READ', 'DOCUMENT_DOWNLOAD'))
    OR (r.code = 'VENDOR' AND p.code IN ('DOCUMENT_UPLOAD', 'DOCUMENT_READ', 'DOCUMENT_DOWNLOAD'))
    OR (r.code = 'AUDITOR' AND p.code IN ('AUDIT_READ'))
)
ON CONFLICT DO NOTHING;