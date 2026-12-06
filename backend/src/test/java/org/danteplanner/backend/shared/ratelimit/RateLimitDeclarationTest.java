package org.danteplanner.backend.shared.ratelimit;

import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

import jakarta.servlet.DispatcherType;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitDeclarationTest {

    @Test
    void of_WhenTheHandlerIsNotAHandlerMethod_IsNotMetered() {
        assertThat(RateLimitInterceptor.Declaration.of(new Object(), DispatcherType.REQUEST))
                .isEqualTo(new RateLimitInterceptor.Declaration.NotMetered());
    }

    @Test
    void of_WhenAnAsyncDispatchReachesARateLimitedHandler_IsNotMetered() throws Exception {
        assertThat(RateLimitInterceptor.Declaration.of(handler(new Undeclared(), "limited"), DispatcherType.ASYNC))
                .isEqualTo(new RateLimitInterceptor.Declaration.NotMetered());
    }

    @Test
    void of_WhenAnErrorDispatchReachesARateLimitedHandler_IsNotMetered() throws Exception {
        assertThat(RateLimitInterceptor.Declaration.of(handler(new Undeclared(), "limited"), DispatcherType.ERROR))
                .isEqualTo(new RateLimitInterceptor.Declaration.NotMetered());
    }

    @Test
    void of_WhenTheMethodIsExempt_IsNotMetered() throws Exception {
        assertThat(RateLimitInterceptor.Declaration.of(handler(new TypeLimited(), "exempt"), DispatcherType.REQUEST))
                .isEqualTo(new RateLimitInterceptor.Declaration.NotMetered());
    }

    @Test
    void of_WhenTheMethodDeclaresAPolicy_IsDeclaredWithTheMethodsPolicy() throws Exception {
        HandlerMethod limited = handler(new TypeLimited(), "limited");

        assertThat(RateLimitInterceptor.Declaration.of(limited, DispatcherType.REQUEST))
                .isEqualTo(new RateLimitInterceptor.Declaration.Declared(
                        limited.getMethodAnnotation(RateLimited.class)));
    }

    @Test
    void of_WhenOnlyTheTypeDeclaresAPolicy_IsDeclaredWithTheTypesPolicy() throws Exception {
        assertThat(RateLimitInterceptor.Declaration.of(handler(new TypeLimited(), "inherited"), DispatcherType.REQUEST))
                .isEqualTo(new RateLimitInterceptor.Declaration.Declared(
                        TypeLimited.class.getAnnotation(RateLimited.class)));
    }

    @Test
    void of_WhenNeitherDeclaresAPolicy_IsUndeclaredWithTheHandler() throws Exception {
        HandlerMethod bare = handler(new Undeclared(), "bare");

        assertThat(RateLimitInterceptor.Declaration.of(bare, DispatcherType.REQUEST))
                .isEqualTo(new RateLimitInterceptor.Declaration.Undeclared(bare));
    }

    private static HandlerMethod handler(Object bean, String method) throws NoSuchMethodException {
        return new HandlerMethod(bean, bean.getClass().getDeclaredMethod(method));
    }

    @RateLimited(RateLimitPolicy.CRUD)
    static class TypeLimited {

        @RateLimited(RateLimitPolicy.COMMENT)
        void limited() {
        }

        void inherited() {
        }

        @RateLimitExempt
        void exempt() {
        }
    }

    static class Undeclared {

        @RateLimited(RateLimitPolicy.COMMENT)
        void limited() {
        }

        void bare() {
        }
    }
}
