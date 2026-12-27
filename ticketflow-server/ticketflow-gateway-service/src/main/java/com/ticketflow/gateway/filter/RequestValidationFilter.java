package com.ticketflow.gateway.filter;


import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.ticketflow.gateway.config.RequestTemporaryWrapper;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.ArgumentError;
import com.ticketflow.exception.ArgumentException;
import com.ticketflow.gateway.ratelimit.RateLimiter;
import com.ticketflow.gateway.ratelimit.RateLimiterProperty;
import com.ticketflow.gateway.config.GatewayProperty;
import com.ticketflow.gateway.service.GatewayChannelDataService;
import com.ticketflow.gateway.service.TokenService;

import com.ticketflow.util.StringUtil;
import com.ticketflow.gateway.service.GatewayUserVo;
import com.ticketflow.contract.vo.GetChannelDataVo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Lazy;
import org.springframework.cloud.gateway.filter.factory.rewrite.CachedBodyOutputMessage;
import org.springframework.cloud.gateway.support.BodyInserterContext;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.PathMatcher;
import org.springframework.web.reactive.function.BodyInserter;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static com.ticketflow.constant.Constant.CODE;
import static com.ticketflow.constant.Constant.USER_ID;

/**
 * Gateway 请求入口过滤器（order=-2，最高优先级）。
 * 职责链：RateLimiter（自适应信号量熔断）→ Token 验证（渠道→JWT）→
 * 透传 header（userId/code）→ 下游微服务
 * <p>
 * 请求路径：
 * 1. rateLimiterProperty.rateSwitch 开启时，优先通过 RateLimiter 争取 Semaphore 许可
 * 2. JSON 请求：readBody() 异步捕获 body → doExecute() 校验渠道/token → 注入 header
 * 3. 非 JSON 请求：直接透传
 * <p>
 * 注意：链路中抛出 TicketFlowFrameException 会被全局 ErrorHandler 捕获并返回统一 JSON 错误响应
 * <p>
 * 说明：请求体不加解密与 RSA 验签。前端签名私钥随 bundle 公开，签名门在攻击者面前恒定可伪造，
 * 属于「抬高脚本化门槛」而不构成身份边界；真正的边界是 token + 内部令牌 + 限流。
 * 因此网关只做渠道解析与 token 校验，业务请求体原样透传给下游。
 * <p>
 * 说明：链路追踪上下文（W3C traceparent）由 OpenTelemetry Java Agent 在网关入口自动生成并注入下游，
 * 不再自研 traceId Header 透传。
 */

@Component
@Slf4j
public class RequestValidationFilter implements GlobalFilter, Ordered {

    /** 网关内部暂存请求体 / token 的 map key；与下游请求头无关。 */
    private static final String REQUEST_BODY = "body";

    /** 外部客户端携带 token 的请求头名。 */
    private static final String TOKEN = "token";

    private static final PathMatcher PATH_MATCHER = new AntPathMatcher();

    private final ServerCodecConfigurer serverCodecConfigurer;
    private final GatewayChannelDataService channelDataService;
    private final TokenService tokenService;
    private final GatewayProperty gatewayProperty;
    private final RateLimiterProperty rateLimiterProperty;
    private final RateLimiter rateLimiter;

    /**
     * {@code channelDataService} 必须懒注入：它依赖 Feign 的 {@code UserClient}，
     * 而 Feign 客户端的构建又会要求网关的 {@code filteringWebHandler}，后者要收集全部
     * WebFilter —— 形成 RequestValidationFilter → GatewayChannelDataService → UserClient →
     * filteringWebHandler → RequestValidationFilter 的构造器循环。
     * 注入代理而不是真实对象即可把这条边推迟到首次调用，既不断开业务依赖，也不放宽全局循环引用开关。
     */
    public RequestValidationFilter(ServerCodecConfigurer serverCodecConfigurer,
                                   @Lazy GatewayChannelDataService channelDataService,
                                   TokenService tokenService,
                                   GatewayProperty gatewayProperty,
                                   RateLimiterProperty rateLimiterProperty,
                                   RateLimiter rateLimiter) {
        this.serverCodecConfigurer = serverCodecConfigurer;
        this.channelDataService = channelDataService;
        this.tokenService = tokenService;
        this.gatewayProperty = gatewayProperty;
        this.rateLimiterProperty = rateLimiterProperty;
        this.rateLimiter = rateLimiter;
    }

    /**
     * 请求入口：跳过 {@code /actuator}；开启单机限流时先申请许可，链路结束或同步异常时释放。
     *
     * @param exchange 当前请求交换
     * @param chain    过滤器链
     * @return 处理结果
     */
    @Override
    public Mono<Void> filter(final ServerWebExchange exchange, final GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (path.startsWith("/actuator")) {
            return chain.filter(exchange);
        }
        if (rateLimiterProperty.getRateSwitch()) {
            rateLimiter.acquire();
            try {
                return doFilter(exchange, chain)
                        .doFinally(signalType -> rateLimiter.release());
            } catch (Throwable e) {
                // doFilter 可能同步抛出（如非 JSON 路径）时 doFinally 还没挂上，
                // 不释放会让许可泄漏、信号量被逐步耗尽直到网关整体拒绝服务
                rateLimiter.release();
                throw e;
            }
        } else {
            return doFilter(exchange, chain);
        }
    }

    /**
     * 按请求类型分流：JSON 请求先读 body 再校验；非 JSON 请求在弹性线程池执行校验并注入身份头。
     * <p>
     * 两条路径都会先剥离客户端可能伪造的 {@code userId}/{@code code}，再写入网关注入的权威值。
     *
     * @param exchange 当前请求交换
     * @param chain    过滤器链
     * @return 处理结果
     */
    public Mono<Void> doFilter(final ServerWebExchange exchange, final GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        MediaType contentType = request.getHeaders().getContentType();
        // application json 请求
        if (Objects.nonNull(contentType) && contentType.toString().toLowerCase().contains(MediaType.APPLICATION_JSON_VALUE.toLowerCase())) {
            return readBody(exchange, chain);
        } else {
            // doExecute 内含同步 Redis/Feign，放到弹性线程池执行，避免阻塞 WebFlux 事件循环
            return Mono.fromCallable(() -> {
                        Map<String, String> map = doExecute("", exchange);
                        map.remove(REQUEST_BODY);
                        return map;
                    })
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMap(map -> {
                        // 必须 build() 并重新挂回 exchange：ServerHttpRequest.Builder.mutate() 复制了一份
                        // headers，consumer 只作用于该副本，不 build() 时注入/剥离全部丢弃，
                        // 既拿不到 userId/code，也无法阻止客户端伪造的 userId 透传给下游
                        ServerHttpRequest mutatedRequest = request.mutate().headers(httpHeaders -> {
                            // 先剥离外部客户端可能伪造的内部身份头，再由网关注入验签得到的权威值，
                            // 避免下游 BaseParameterFilter 把伪造的 userId/code 当成登录用户
                            httpHeaders.remove(USER_ID);
                            httpHeaders.remove(CODE);
                            map.forEach(httpHeaders::set);
                        }).build();
                        return chain.filter(exchange.mutate().request(mutatedRequest).build());
                    });
        }
    }

    private Mono<Void> readBody(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (log.isDebugEnabled()) {
            log.debug("current thread readBody : {}", Thread.currentThread().getName());
        }
        RequestTemporaryWrapper requestTemporaryWrapper = new RequestTemporaryWrapper();

        // WebFlux 反应式 body 读取：bodyToMono → execute() 校验渠道/token 并注入参数 → 缓存 body 供下游读取
        ServerRequest serverRequest = ServerRequest.create(exchange, serverCodecConfigurer.getReaders());
        // execute() 内含同步 Redis/Feign（GatewayChannelDataService 还会 future.get），
        // 必须切到弹性线程池，否则整段校验会在事件循环线程上阻塞
        Mono<String> modifiedBody = serverRequest
                .bodyToMono(String.class)
                .flatMap(originalBody -> Mono.fromCallable(() -> execute(requestTemporaryWrapper, originalBody, exchange))
                        .subscribeOn(Schedulers.boundedElastic()))
                .switchIfEmpty(Mono.defer(() -> Mono.fromCallable(() -> execute(requestTemporaryWrapper, "", exchange))
                        .subscribeOn(Schedulers.boundedElastic())));

        // 将处理后的 body 写入 CachedBodyOutputMessage（必须移除 Content-Length 让 WebFlux 重新计算 chunked 或新长度）
        BodyInserter bodyInserter = BodyInserters.fromPublisher(modifiedBody, String.class);
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(exchange.getRequest().getHeaders());
        headers.remove(HttpHeaders.CONTENT_LENGTH);

        CachedBodyOutputMessage outputMessage = new CachedBodyOutputMessage(exchange, headers);
        return bodyInserter
                .insert(outputMessage, new BodyInserterContext())
                .then(Mono.defer(() -> chain.filter(
                        exchange.mutate().request(decorateHead(exchange, headers, outputMessage, requestTemporaryWrapper)).build()
                )))
                .onErrorResume((Function<Throwable, Mono<Void>>) throwable -> Mono.error(throwable));
    }

    /**
     * 执行渠道与 token 校验，把待注入下游的请求头暂存到 wrapper，并返回原始请求体。
     *
     * @param requestTemporaryWrapper 网关内部暂存包装
     * @param requestBody             原始请求体（可为空串）
     * @param exchange                当前请求交换
     * @return 原请求体，供下游读取
     */
    public String execute(RequestTemporaryWrapper requestTemporaryWrapper, String requestBody, ServerWebExchange exchange) {
        // 进行业务验证，并将相关参数放入map
        Map<String, String> map = doExecute(requestBody, exchange);
        String body = map.get(REQUEST_BODY);
        map.remove(REQUEST_BODY);
        requestTemporaryWrapper.setMap(map);
        return body;
    }

    private Map<String, String> doExecute(String originalBody, ServerWebExchange exchange) {
        ServerHttpRequest request = exchange.getRequest();
        String requestBody = originalBody;
        Map<String, String> bodyContent = new HashMap<>(32);
        if (StringUtil.isNotEmpty(originalBody)) {
            bodyContent = JSON.parseObject(originalBody, Map.class);
        }
        String code = null;
        String token;
        String userId = null;
        String url = request.getPath().value();
        boolean needCheckTokenResult = needCheckToken(url);
        code = bodyContent.get(CODE);
        // getHeaders()/getQueryParams() 在 ServerHttpRequest 契约里恒非 null（没有就是空集合），
        // 判空只会掩盖「上游构造了非法 exchange」这类真问题。
        if (StringUtil.isEmpty(code)) {
            code = request.getHeaders().getFirst(CODE);
        }
        if (StringUtil.isEmpty(code)) {
            code = request.getQueryParams().getFirst(CODE);
        }
        // 默认渠道兼容兜底：若未显式指定渠道 code，以 PC 网站端 "0001" 兼容兜底
        if (StringUtil.isEmpty(code)) {
            code = "0001";
        }
        token = request.getHeaders().getFirst(TOKEN);

        // 1. Token 校验：独立于 Body 是否存在。只要 URL 属于受保护路径（needCheckTokenResult），必须校验 Token
        if (needCheckTokenResult) {
            if (StringUtil.isEmpty(token)) {
                ArgumentError argumentError = new ArgumentError();
                argumentError.setArgumentName(TOKEN);
                argumentError.setMessage("token参数为空");
                List<ArgumentError> argumentErrorList = new ArrayList<>();
                argumentErrorList.add(argumentError);
                throw new ArgumentException(BaseCode.ARGUMENT_EMPTY.getCode(), argumentErrorList);
            }
            if (StringUtil.isEmpty(code)) {
                ArgumentError argumentError = new ArgumentError();
                argumentError.setArgumentName(CODE);
                argumentError.setMessage("code参数为空");
                List<ArgumentError> argumentErrorList = new ArrayList<>();
                argumentErrorList.add(argumentError);
                throw new ArgumentException(BaseCode.ARGUMENT_EMPTY.getCode(), argumentErrorList);
            }
            GetChannelDataVo channelDataVo = channelDataService.getChannelDataByCode(code);
            GatewayUserVo userVo = tokenService.getUser(token, code, channelDataVo.getTokenSecret());
            userId = userVo.getId();
        }

        // 2. 部分公开接口额外尝试通过 token 提取 userId（若携带了 token）
        // 公开接口仅把 userId 用作可选预热（如 /program/detail），不能因为本地残留的过期/已登出 token
        // 把公开页面整个拦断；解析失败时降级为匿名请求，受保护接口仍由上面的 needCheckTokenResult 严格拦截。
        if (StringUtil.isEmpty(userId) && checkNeedUserId(url) && StringUtil.isNotEmpty(token) && StringUtil.isNotEmpty(code)) {
            try {
                GetChannelDataVo channelDataVo = channelDataService.getChannelDataByCode(code);
                GatewayUserVo userVo = tokenService.getUser(token, code, channelDataVo.getTokenSecret());
                userId = userVo.getId();
            } catch (RuntimeException ex) {
                log.debug("公开接口可选身份解析失败，降级为匿名访问 url={} reason={}", url, ex.getMessage());
            }
        }
        Map<String, String> map = new HashMap<>(4);
        map.put(REQUEST_BODY, requestBody);
        if (StringUtil.isNotEmpty(code)) {
            map.put(CODE, code);
        }
        if (StringUtil.isNotEmpty(userId)) {
            map.put(USER_ID, userId);
        }
        return map;
    }

    /**
     * 将网关层request请求头中的重要参数传递给后续的微服务中
     */
    private ServerHttpRequestDecorator decorateHead(ServerWebExchange exchange, HttpHeaders headers, CachedBodyOutputMessage outputMessage, RequestTemporaryWrapper requestTemporaryWrapper) {
        return new ServerHttpRequestDecorator(exchange.getRequest()) {
            @Override
            public HttpHeaders getHeaders() {
                long contentLength = headers.getContentLength();
                HttpHeaders newHeaders = new HttpHeaders();
                newHeaders.putAll(headers);
                // 剥离外部客户端可能伪造的内部身份头，仅保留网关注入的权威 userId/code（setAll 覆盖）
                newHeaders.remove(USER_ID);
                newHeaders.remove(CODE);
                Map<String, String> map = requestTemporaryWrapper.getMap();
                if (CollectionUtil.isNotEmpty(map)) {
                    newHeaders.setAll(map);
                }
                if (contentLength > 0) {
                    newHeaders.setContentLength(contentLength);
                } else {
                    newHeaders.set(HttpHeaders.TRANSFER_ENCODING, "chunked");
                }
                return newHeaders;
            }

            @Override
            public Flux<DataBuffer> getBody() {
                return outputMessage.getBody();
            }
        };
    }

    /**
     * 过滤器顺序：-2，位于单机限流（-3）之后、准入通行证（-1）之前。
     */
    @Override
    public int getOrder() {
        return -2;
    }

    /**
     * 判断路径是否需要登录态：按配置 {@code check-token-paths} 匹配规范化后的路径。
     *
     * @param url 请求路径
     * @return true 表示必须携带有效 token
     */
    public boolean needCheckToken(String url) {
        String canonicalUrl = InternalAccessFilter.canonicalize(url);
        for (String checkTokenPath : gatewayProperty.getCheckTokenPaths()) {
            if (PATH_MATCHER.match(checkTokenPath, canonicalUrl)) {
                return true;
            }
        }
        return false;
    }

    private boolean checkNeedUserId(String url) {
        String canonicalUrl = InternalAccessFilter.canonicalize(url);
        for (String userIdPath : gatewayProperty.getUserIdPaths()) {
            if (PATH_MATCHER.match(userIdPath, canonicalUrl)) {
                return true;
            }
        }
        return false;
    }
}
