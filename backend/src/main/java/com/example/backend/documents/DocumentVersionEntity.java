package com.example.backend.documents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "document_versions")
public class DocumentVersionEntity {

    @Id
    private UUID id;

    @Column(name = "document_id", nullable = false)
    private UUID documentId;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Column(name = "storage_key", nullable = false, unique = true)
    private String storageKey;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "mime_type")
    private String mimeType;

    @Column(name = "encryption_alg", length = 32)
    private String encryptionAlg;

    @Column(name = "wrapped_dek", columnDefinition = "bytea")
    private byte[] wrappedDek;

    @Column(name = "kek_key_id", length = 128)
    private String kekKeyId;

    @Column(name = "dek_wrap_alg", length = 32)
    private String dekWrapAlg;

    @Column(name = "dek_wrap_iv", columnDefinition = "bytea")
    private byte[] dekWrapIv;

    @Column(name = "base_iv", columnDefinition = "bytea")
    private byte[] baseIv;

    @Column(name = "chunk_size_bytes")
    private Integer chunkSizeBytes;

    @Column(name = "ciphertext_size_bytes")
    private Long ciphertextSizeBytes;

    @Column(name = "plaintext_sha256", length = 64)
    private String plaintextSha256;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "aad_context", columnDefinition = "jsonb")
    private String aadContext;

    @Column(name = "encryption_status", nullable = false, length = 32)
    private String encryptionStatus = "ACTIVE";

    @Column(name = "kek_rotated_at")
    private OffsetDateTime kekRotatedAt;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getDocumentId() {
        return documentId;
    }

    public void setDocumentId(UUID documentId) {
        this.documentId = documentId;
    }

    public int getVersionNo() {
        return versionNo;
    }

    public void setVersionNo(int versionNo) {
        this.versionNo = versionNo;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public void setStorageKey(String storageKey) {
        this.storageKey = storageKey;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public void setSizeBytes(long sizeBytes) {
        this.sizeBytes = sizeBytes;
    }

    public String getMimeType() {
        return mimeType;
    }

    public void setMimeType(String mimeType) {
        this.mimeType = mimeType;
    }

    public String getEncryptionAlg() {
        return encryptionAlg;
    }

    public void setEncryptionAlg(String encryptionAlg) {
        this.encryptionAlg = encryptionAlg;
    }

    public byte[] getWrappedDek() {
        return wrappedDek;
    }

    public void setWrappedDek(byte[] wrappedDek) {
        this.wrappedDek = wrappedDek;
    }

    public String getKekKeyId() {
        return kekKeyId;
    }

    public void setKekKeyId(String kekKeyId) {
        this.kekKeyId = kekKeyId;
    }

    public String getDekWrapAlg() {
        return dekWrapAlg;
    }

    public void setDekWrapAlg(String dekWrapAlg) {
        this.dekWrapAlg = dekWrapAlg;
    }

    public byte[] getDekWrapIv() {
        return dekWrapIv;
    }

    public void setDekWrapIv(byte[] dekWrapIv) {
        this.dekWrapIv = dekWrapIv;
    }

    public byte[] getBaseIv() {
        return baseIv;
    }

    public void setBaseIv(byte[] baseIv) {
        this.baseIv = baseIv;
    }

    public Integer getChunkSizeBytes() {
        return chunkSizeBytes;
    }

    public void setChunkSizeBytes(Integer chunkSizeBytes) {
        this.chunkSizeBytes = chunkSizeBytes;
    }

    public Long getCiphertextSizeBytes() {
        return ciphertextSizeBytes;
    }

    public void setCiphertextSizeBytes(Long ciphertextSizeBytes) {
        this.ciphertextSizeBytes = ciphertextSizeBytes;
    }

    public String getPlaintextSha256() {
        return plaintextSha256;
    }

    public void setPlaintextSha256(String plaintextSha256) {
        this.plaintextSha256 = plaintextSha256;
    }

    public String getAadContext() {
        return aadContext;
    }

    public void setAadContext(String aadContext) {
        this.aadContext = aadContext;
    }

    public String getEncryptionStatus() {
        return encryptionStatus;
    }

    public void setEncryptionStatus(String encryptionStatus) {
        this.encryptionStatus = encryptionStatus;
    }

    public OffsetDateTime getKekRotatedAt() {
        return kekRotatedAt;
    }

    public void setKekRotatedAt(OffsetDateTime kekRotatedAt) {
        this.kekRotatedAt = kekRotatedAt;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(OffsetDateTime createdAt) {
        this.createdAt = createdAt;
    }
}