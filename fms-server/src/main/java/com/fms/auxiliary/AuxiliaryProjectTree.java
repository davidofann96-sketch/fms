package com.fms.auxiliary;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 从当前企业排他写事务读取全部项目和跨类型异常边，包含停用值。 */
final class AuxiliaryProjectTree {
    static final String VERSION = "V1_1_31__auxiliary_project_parent.sql";
    static final String SHA256 = "76663F8A27E07CB71E81C48329E52C9E5344E1724BA5CBFE7B842CEACCDD860E";
    record Node(long id, String dimCode, Long parentId, int enabled) { }
    private final Map<Long, Node> nodes = new HashMap<>();

    AuxiliaryProjectTree(List<Node> rows) {
        for (Node row : rows) {
            if (row == null || row.id() <= 0 || !"PROJECT".equals(row.dimCode())
                || (row.enabled() != 0 && row.enabled() != 1) || nodes.put(row.id(), row) != null) {
                throw new TenantLifecycleFenceException("项目层级事实无效");
            }
        }
        if (!validForest()) throw new TenantLifecycleFenceException("现有项目层级不可核实");
    }

    void requirePlacement(Long movingId, Long parentId) {
        if (parentId != null && (!nodes.containsKey(parentId) || nodes.get(parentId).enabled() != 1)) {
            throw new BusinessException(400101, "上级项目不可用", HttpStatus.BAD_REQUEST);
        }
        long id = movingId == null ? 0 : movingId;
        if (movingId != null && !nodes.containsKey(id)) {
            throw new TenantLifecycleFenceException("当前项目层级不可核实");
        }
        nodes.put(id, new Node(id, "PROJECT", parentId, 1));
        if (!validForest()) {
            throw new BusinessException(400101, "项目层级不能成环或超过三级", HttpStatus.BAD_REQUEST);
        }
    }

    private boolean validForest() {
        for (Node node : nodes.values()) {
            int level = 1;
            while (node.parentId() != null) {
                if (++level > 3) return false;
                node = nodes.get(node.parentId());
                if (node == null) return false;
            }
        }
        return true;
    }
}
