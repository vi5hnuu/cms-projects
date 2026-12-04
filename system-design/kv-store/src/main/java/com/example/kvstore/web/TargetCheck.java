package com.example.kvstore.web;

import com.example.kvstore.node.KvNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Nodes are identified by id, not by address. Every node-to-node request names the node it is meant for, and
 * a node refuses requests meant for another one (421 Misdirected Request). Without this, a restarted container
 * that got another node's old IP address would accept, say, hints addressed to that node, and the sender would
 * delete them as delivered.
 */
@Configuration
class TargetCheck implements WebMvcConfigurer {

    static final String HEADER = "X-Kv-Target";
    private final KvNode node;

    TargetCheck(KvNode node) {
        this.node = node;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (node.self().id().equals(request.getHeader(HEADER))) {
                    return true;
                }
                response.setStatus(421);
                return false;
            }
        }).addPathPatterns("/internal/**");
    }
}
