package com.story.gateway.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StreamUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

@Slf4j
@RestController
@RequestMapping
@RequiredArgsConstructor
public class GatewayController {

    @Qualifier("backendWebClient")
    private final WebClient backendWebClient;

    @Qualifier("relayWebClient")
    private final WebClient relayWebClient;

    /**
     * /api/* 경로는 Backend 서버로 프록시
     */
    @RequestMapping(value = "/api/**", method = {RequestMethod.GET, RequestMethod.POST, 
            RequestMethod.PUT, RequestMethod.DELETE, RequestMethod.PATCH, RequestMethod.OPTIONS})
    public Mono<ResponseEntity<Object>> proxyToBackend(
            HttpServletRequest request,
            @RequestBody(required = false) String body) {
        
        String path = extractPath(request, "/api");
        log.debug("Proxying to Backend: {} {}", request.getMethod(), path);
        
        return proxyRequest(backendWebClient, request, path, body);
    }

    /**
     * /ai/* 경로는 Backend-Relay 서버로 프록시
     */
    @RequestMapping(value = "/ai/**", method = {RequestMethod.GET, RequestMethod.POST, 
            RequestMethod.PUT, RequestMethod.DELETE, RequestMethod.PATCH, RequestMethod.OPTIONS})
    public Mono<ResponseEntity<Object>> proxyToRelay(
            HttpServletRequest request,
            @RequestBody(required = false) String body) {
        
        String path = extractPath(request, "/ai");
        log.debug("Proxying to Backend-Relay: {} {}", request.getMethod(), path);
        
        return proxyRequest(relayWebClient, request, path, body);
    }

    /**
     * 요청을 실제 백엔드 서버로 프록시
     */
    private Mono<ResponseEntity<Object>> proxyRequest(
            WebClient webClient,
            HttpServletRequest request,
            String path,
            String body) {
        
        HttpMethod method = HttpMethod.valueOf(request.getMethod());
        
        // 헤더 복사 (중요한 헤더만)
        HttpHeaders headers = new HttpHeaders();
        Enumeration<String> headerNames = request.getHeaderNames();
        while (headerNames.hasMoreElements()) {
            String headerName = headerNames.nextElement();
            // Host, Connection 등은 제외
            if (!shouldSkipHeader(headerName)) {
                Enumeration<String> headerEnum = request.getHeaders(headerName);
                List<String> headerValues = Collections.list(headerEnum);
                headers.put(headerName, headerValues);
            }
        }

        // WebClient 요청 빌더 생성
        WebClient.RequestBodySpec requestSpec = webClient
                .method(method)
                .uri(path)
                .headers(httpHeaders -> httpHeaders.addAll(headers));

        // Body가 있는 경우 추가
        WebClient.RequestHeadersSpec<?> finalSpec;
        if (body != null && !body.isEmpty() && 
            (method == HttpMethod.POST || method == HttpMethod.PUT || method == HttpMethod.PATCH)) {
            finalSpec = requestSpec.bodyValue(body);
        } else {
            finalSpec = requestSpec;
        }

        // 요청 실행 및 응답 처리
        return finalSpec
                .retrieve()
                .toEntity(Object.class)
                .doOnSuccess(response -> {
                    log.debug("Response from backend: Status={}, Headers={}", 
                            response.getStatusCode(), response.getHeaders());
                })
                .doOnError(error -> {
                    if (error instanceof WebClientResponseException) {
                        WebClientResponseException ex = (WebClientResponseException) error;
                        log.error("Error proxying request: Status={}, Body={}", 
                                ex.getStatusCode(), ex.getResponseBodyAsString());
                    } else {
                        log.error("Error proxying request", error);
                    }
                })
                .onErrorResume(WebClientResponseException.class, ex -> {
                    // 백엔드 서버의 에러 응답을 그대로 전달
                    return Mono.just(ResponseEntity
                            .status(ex.getStatusCode())
                            .headers(ex.getHeaders())
                            .body(ex.getResponseBodyAsString()));
                });
    }

    /**
     * 요청 경로에서 프리픽스 제거
     */
    private String extractPath(HttpServletRequest request, String prefix) {
        String requestURI = request.getRequestURI();
        String path = requestURI.startsWith(prefix) 
                ? requestURI.substring(prefix.length()) 
                : requestURI;
        
        // 쿼리 스트링 추가
        String queryString = request.getQueryString();
        if (queryString != null && !queryString.isEmpty()) {
            path += "?" + queryString;
        }
        
        return path;
    }

    /**
     * 프록시 시 제외할 헤더 목록
     */
    private boolean shouldSkipHeader(String headerName) {
        String lowerHeader = headerName.toLowerCase();
        return lowerHeader.equals("host") ||
               lowerHeader.equals("connection") ||
               lowerHeader.equals("content-length") ||
               lowerHeader.equals("transfer-encoding");
    }
}

