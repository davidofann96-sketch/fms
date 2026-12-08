package com.fms.printtemplate;

import com.fms.external.ExternalCachedBodyHttpServletRequest;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;
import java.io.IOException;
import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.StandardMultipartHttpServletRequest;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** 仅模板图片POST使用自己的8 MiB文件额度，其余上传继续由原有Servlet配置处理。 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
class PrintTemplateImageMultipartFilter extends OncePerRequestFilter {
    private static final Pattern PATH = Pattern.compile("/api/v1/print-templates/[1-9][0-9]{0,18}/image-resources");
    private static final int MAX_BODY = PrintTemplateImage.MAX_BYTES + 64 * 1024;
    private final ObjectProvider<HandlerExceptionResolver> errors;

    PrintTemplateImageMultipartFilter(@Qualifier("handlerExceptionResolver") ObjectProvider<HandlerExceptionResolver> errors) {
        this.errors = errors;
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String type = request.getContentType();
        return !"POST".equals(request.getMethod()) || !PATH.matcher(request.getServletPath()).matches()
            || type == null || !type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT).equals("multipart/form-data");
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        StandardMultipartHttpServletRequest multipart;
        try {
            var parts = ExternalCachedBodyHttpServletRequest.boundedParts(request, MAX_BODY);
            if (parts.size() != 1) throw PrintTemplateImage.invalid();
            var file = parts.iterator().next();
            if (!"file".equals(file.getName()) || file.getSubmittedFileName() == null
                || file.getSize() <= 0 || file.getSize() > PrintTemplateImage.MAX_BYTES) throw PrintTemplateImage.invalid();
            multipart = new StandardMultipartHttpServletRequest(new HttpServletRequestWrapper(request) {
                @Override public Collection<Part> getParts() { return parts; }
                @Override public Part getPart(String name) { return "file".equals(name) ? file : null; }
            });
        } catch (IOException | ServletException | MultipartException | com.fms.common.exception.BusinessException failure) {
            var invalid = PrintTemplateImage.invalid();
            if (errors.getObject().resolveException(request, response, null, invalid) == null) throw invalid;
            return;
        }
        chain.doFilter(multipart, response);
    }
}
