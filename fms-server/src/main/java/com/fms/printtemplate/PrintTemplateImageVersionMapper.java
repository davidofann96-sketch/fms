package com.fms.printtemplate;

import com.fms.tenant.TenantTableRouteService.PrintManageScope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface PrintTemplateImageVersionMapper {
    @Select("""
        SELECT EXISTS (
            SELECT 1 FROM `${scope.enterprisePrintTemplateVersionTable}`
             WHERE template_id=#{templateId} AND (
                 JSON_CONTAINS(IF(JSON_VALID(layout_json),layout_json,'{}'),
                     JSON_OBJECT('type','image','resourceId',#{id}),'$.nodes')
                 OR JSON_CONTAINS(IF(JSON_VALID(layout_json),layout_json,'{}'),
                     JSON_OBJECT('type','logo','resourceId',#{id}),'$.nodes')))
        """)
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    boolean hasSavedReference(@Param("scope") PrintManageScope scope, @Param("templateId") long templateId,
        @Param("id") String id);
}
