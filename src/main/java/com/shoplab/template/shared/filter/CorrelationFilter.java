package com.shoplab.template.shared.filter;

import io.micrometer.context.integration.Slf4jThreadLocalAccessor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import java.util.Map;
import java.util.UUID;

/**
 * Filtro reactivo de correlación.
 * Extrae o genera el encabezado X-Request-Id y lo propaga en el contexto reactivo y la cabecera de respuesta.
 * Del contexto llega al MDC de cada hilo (ver ReactorContextConfig): no se escribe en el MDC a mano, porque el
 * valor se quedaría en un hilo que después atiende otra petición.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationFilter implements WebFilter {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String MDC_REQUEST_ID_KEY = "requestId";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String requestId = exchange.getRequest().getHeaders().getFirst(REQUEST_ID_HEADER);
        if (requestId == null || requestId.isBlank()) {
            requestId = UUID.randomUUID().toString();
        }

        final String finalRequestId = requestId;
        exchange.getResponse().getHeaders().add(REQUEST_ID_HEADER, finalRequestId);

        return chain.filter(exchange)
                .contextWrite(Context.of(
                        MDC_REQUEST_ID_KEY, finalRequestId,
                        Slf4jThreadLocalAccessor.KEY, Map.of(MDC_REQUEST_ID_KEY, finalRequestId)));
    }
}
