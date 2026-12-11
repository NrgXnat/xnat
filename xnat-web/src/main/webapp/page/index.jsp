<%@ page contentType="text/html" pageEncoding="UTF-8" trimDirectiveWhitespaces="true" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ taglib prefix="fn" uri="http://java.sun.com/jsp/jstl/functions" %>
<%@ taglib prefix="pg" tagdir="/WEB-INF/tags/page" %>

<%--
  ~ web: index.jsp
  ~ XNAT http://www.xnat.org
  ~ Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
  ~ All Rights Reserved
  ~
  ~ Released under the Simplified BSD.
  --%>

<pg:wrapper>
    <pg:xnat>

        <c:set var="incl" value="content.jsp"/>

        <%-- The view names a folder under /page/. Anything that could lead out of it is ignored. --%>
        <c:if test="${not empty param.view && !fn:contains(param.view, '..') && !fn:contains(param.view, ':') && !fn:contains(param.view, '%') && !fn:contains(param.view, '\\\\')}">
            <c:set var="incl" value="/page/${param.view}/content.jsp"/>
        </c:if>

        <jsp:include page="${incl}"/>

    </pg:xnat>
</pg:wrapper>
