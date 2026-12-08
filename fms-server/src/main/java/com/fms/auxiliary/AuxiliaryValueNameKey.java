package com.fms.auxiliary;

import com.fms.tenant.TenantLifecycleFenceException;
import java.nio.charset.StandardCharsets;

/** 企业辅助值名称的正式存储键及同版启用凭据。 */
public final class AuxiliaryValueNameKey {
    public static final String SCHEMA_VERSION = "V1_1_30__auxiliary_value_name_keys.sql";
    public static final String ALGORITHM_VERSION = "N1-U15.1";
    private static final String SCHEMA_SHA256 = "1D79B4142F2A665611074C2B98CF977295F2E0DE2EA204FDF6965864C3871CFC";

    private AuxiliaryValueNameKey() {}

    public static void requireInstalled(String digest) {
        if (!SCHEMA_SHA256.equals(digest)) {
            throw new TenantLifecycleFenceException("企业辅助值名称键尚未完成同版切换");
        }
    }

    public static byte[] forNewName(String original) {
        return AuxiliaryNameKey.forNewName(original).getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] forStoredName(String original) {
        return AuxiliaryNameKey.forLookup(original).getBytes(StandardCharsets.UTF_8);
    }
}
