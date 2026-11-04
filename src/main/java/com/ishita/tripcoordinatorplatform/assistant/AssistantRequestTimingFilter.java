package com.ishita.tripcoordinatorplatform.assistant;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Measures message submissions through security, controller execution and response serialization. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
public class AssistantRequestTimingFilter extends OncePerRequestFilter {
    public static final String REQUEST_ID_ATTRIBUTE=AssistantRequestTimingFilter.class.getName()+".requestId";
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(AssistantRequestTimingFilter.class);
    @Override protected boolean shouldNotFilter(HttpServletRequest request){
        return !"POST".equals(request.getMethod()) || !request.getServletPath().matches(
                "(?:/trips/[0-9]+)?/ai/conversations/[0-9a-fA-F-]{36}/messages");
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
            throws ServletException,IOException {
        long started=System.nanoTime();boolean returned=false;
        try {chain.doFilter(request,response);returned=true;}
        finally {
            Object id=request.getAttribute(REQUEST_ID_ATTRIBUTE);
            log.info("Ask AI stage=http_request requestId={} durationMs={} status={} outcome={}",
                    id instanceof UUID?id:"unavailable",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started),
                    returned?response.getStatus():"unresolved",returned?"returned":"failed");
        }
    }
}
