package org.nrg.xnat.event.listeners.methods;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xft.security.UserI;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.security.access.expression.ExpressionUtils;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.FilterInvocation;
import org.springframework.security.web.access.expression.DefaultWebSecurityExpressionHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_ADMIN;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_ANONYMOUS;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_USER;

/**
 * Reads the access expression that the JSP tag file {@code init.tag} uses to set the session variable {@code isAdmin},
 * and evaluates it with Spring Security's {@link DefaultWebSecurityExpressionHandler}, the way the {@code sec:authorize}
 * tag does. {@code isAdmin} decides whether the pages under {@code /page/admin/} (through {@code restricted.tag}) and the
 * Administer menu of the JSP top bar render. The role tables are stood in for by a mock of {@link Roles}; the authority
 * list on each token is the one copied at sign-in.
 */
public class InitTagAdminExpressionTest {
    private static final String  INIT_TAG           = "src/main/webapp/WEB-INF/tags/page/init.tag";
    private static final Pattern IS_ADMIN_AUTHORIZE = Pattern.compile("<sec:authorize access=\"([^\"]+)\">\\s*<c:set var=\"isAdmin\" value=\"true\"");

    private final DefaultWebSecurityExpressionHandler _handler = new DefaultWebSecurityExpressionHandler();
    private final UserI                               _user    = mock(UserI.class);

    private MockedStatic<Roles> _roles;
    private Expression          _expression;

    @Before
    public void setUp() throws IOException {
        final Matcher matcher = IS_ADMIN_AUTHORIZE.matcher(new String(Files.readAllBytes(Paths.get(INIT_TAG)), StandardCharsets.UTF_8));
        assertThat(matcher.find()).as("init.tag sets isAdmin inside a sec:authorize tag").isTrue();
        _expression = _handler.getExpressionParser().parseExpression(matcher.group(1));
        _roles = mockStatic(Roles.class);
    }

    @After
    public void tearDown() {
        _roles.close();
    }

    private boolean isAdmin(final Authentication authentication) {
        final EvaluationContext context = _handler.createEvaluationContext(authentication, new FilterInvocation("/page/admin/", "GET"));
        return ExpressionUtils.evaluateAsBoolean(_expression, context);
    }

    @Test
    public void sessionWhoseAccountLostAdministratorIsNotAdmin() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(false);
        assertThat(isAdmin(new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_ADMIN))).isFalse();
    }

    @Test
    public void sessionWhoseAccountGainedAdministratorIsAdmin() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(true);
        assertThat(isAdmin(new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_USER))).isTrue();
    }

    @Test
    public void anonymousTokenIsNotAdminAndMakesNoRoleLookup() {
        assertThat(isAdmin(new AnonymousAuthenticationToken("key", "guest", AUTHORITIES_ANONYMOUS))).isFalse();
        _roles.verify(() -> Roles.isSiteAdmin(any(UserI.class)), never());
    }

    @Test
    public void guestUserObjectIsNotAdminAndMakesNoRoleLookup() {
        when(_user.isGuest()).thenReturn(true);
        assertThat(isAdmin(new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_ADMIN))).isFalse();
        _roles.verify(() -> Roles.isSiteAdmin(any(UserI.class)), never());
    }
}
