package com.example.backend.storage;

public interface KeyManagementService {

    record WrappedDekResult(
            byte[] wrappedDek,
            String kekKeyId,
            String wrapAlg,
            byte[] wrapIv) {}

    WrappedDekResult wrapDek(byte[] plaintextDek, byte[] aad);

    byte[] unwrapDek(
            byte[] wrappedDek,
            String kekKeyId,
            String wrapAlg,
            byte[] wrapIv,
            byte[] aad);
}