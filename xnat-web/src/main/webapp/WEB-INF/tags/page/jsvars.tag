<%@ tag description="Initialize Variables" pageEncoding="UTF-8" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ taglib prefix="fn" uri="http://java.sun.com/jsp/jstl/functions" %>

<%--
  ~ web: jsvars.tag
  ~ XNAT http://www.xnat.org
  ~ Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
  ~ All Rights Reserved
  ~
  ~ Released under the Simplified BSD.
  --%>

<%-- Each value is escaped as it is written, so a quote mark in one can't end the string it sits in. --%>
<script>
    var PAGE = {};
    PAGE.siteRoot = '${fn:escapeXml(sessionScope.siteRoot)}';
    PAGE.themeName = '${fn:escapeXml(sessionScope.themeName)}';
    PAGE.themeRoot = '${fn:escapeXml(sessionScope.themeRoot)}';
    PAGE.pageRoot = '${fn:escapeXml(sessionScope.pageRoot)}';
    PAGE.username = '${fn:escapeXml(sessionScope.username)}';
    PAGE.isDialog = '${fn:escapeXml(sessionScope.isDialog)}';
    PAGE.isModal = '${fn:escapeXml(sessionScope.isModal)}';
    PAGE.session = {
        username: '${fn:escapeXml(sessionScope.username)}',
        token: '${fn:escapeXml(sessionScope.csrfToken)}',
        expiration: '${fn:escapeXml(sessionScope.sessionExpiration)}'
    };
    PAGE.session.startTime = ('${fn:escapeXml(sessionScope.sessionExpiration)}'.split(',')[0]) * 1;
    PAGE.session.startString = new Date(PAGE.session.startTime).toString();
    PAGE.session.duration = ('${fn:escapeXml(sessionScope.sessionExpiration)}'.split(',')[1]) * 1;
    PAGE.session.endTime = (PAGE.session.startTime + PAGE.session.duration);
    PAGE.session.endString = new Date(PAGE.session.endTime).toString();
    PAGE.session.timeout = PAGE.session.endTime;
    console.log(PAGE);
</script>

<c:set var="hasVars" value="true" scope="request"/>
