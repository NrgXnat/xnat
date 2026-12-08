/*
 * core: org.nrg.xdat.ajax.EmailCustomSearch
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */


package org.nrg.xdat.ajax;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringEscapeUtils;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.security.helpers.EmailRecipients;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.nrg.xft.db.PoolDBUtils;
import org.nrg.xft.security.UserI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletConfig;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;

public class EmailCustomSearch {
    private static final Logger logger = LoggerFactory.getLogger(EmailCustomSearch.class);

    public void send(HttpServletRequest req, HttpServletResponse response, ServletConfig sc) throws IOException {
        String xmlString = req.getParameter("search_xml");

        UserI user = XDAT.getUserDetails();

        String _return;
        if (XDAT.getNotificationsPreferences().getSmtpEnabled()) {
            if (user != null && !user.isGuest()) {
                // The message goes to the To addresses only: XNAT's pages send no others.
                final List<String> tos = EmailRecipients.split(req.getParameter("toAddress"));
                final Optional<String> refusal = tos.isEmpty() ? Optional.of(NO_RECIPIENTS) : EmailRecipients.refusal(user, tos);
                if (refusal.isPresent()) {
                    response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                    _return = "<DIV class=\"error\">" + refusal.get() + "</DIV>";
                } else {
                    String subject = req.getParameter("subject");
                    String message = req.getParameter("message");
                    String[] bccs = XDAT.getNotificationsPreferences().getCopyAdminOnPageEmails() ? StringUtils.split(XDAT.getSiteConfigPreferences().getAdminEmail(), ", ") : null;

                    try {
                        Object search_id = PoolDBUtils.LogCustomSearch(user.getUsername(), xmlString, user.getDBName());
                        String formattedMessage = formatHtmlMessage(user, message, search_id);
                        XDAT.getMailService().sendHtmlMessage(user.getEmail(), tos.toArray(new String[0]), null, bccs, subject, formattedMessage);
                        _return = ("<DIV class=\"warning\">Message sent.</DIV>");
                    } catch (Exception e) {
                        logger.error("", e);
                        _return = ("<DIV class=\"error\">Unable to send mail.</DIV>");
                    }
                }
            } else {
                // The guest account doesn't send email.
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                _return = "<DIV class=\"error\">" + EmailRecipients.LOG_IN + "</DIV>";
            }
        } else {
            _return = "<DIV class=\"error\">SMTP disabled.</DIV>";
        }

        response.setContentType("text/html");
        response.setHeader("Cache-Control", "no-cache");
        response.getWriter().write(_return);
    }

	public String getTxtMessage(HttpServletRequest req, UserI user, String msg, Object search_id) {
		if (req.getParameter("txtmessage") == null) {
            try {

                return user.getFirstname() + " " + user.getLastname() +
                       " thought you might be interested in a data set contained in the " + TurbineUtils.GetSystemName() + "." +
                       " Please follow <" + TurbineUtils.GetFullServerPath() + "/app/action/DisplaySearchAction" +
                       "/search_id/" + search_id +
                       ">this link to view the data.\n\n" +
                       "Message from sender:\n" +
                       msg +
                       "\n\nThis email was sent by the <" + TurbineUtils.GetFullServerPath() + ">XNAT data management system on " + Calendar.getInstance().getTime() + "." +
                       "  If you have questions or concerns, please contact the <" + XDAT.getNotificationsPreferences().getHelpContactInfo() + ">CNDA administrator.";
            } catch (Exception e) {
                logger.error("",e);
                return "error";
            }
        }else{
            return req.getParameter("txtmessage");
        }

    }
    
	private String formatHtmlMessage(UserI user, String msg, Object search_id) {
        try {
            String body = XDAT.getNotificationsPreferences().getEmailMessageDataAlertCustom();
            body = XDAT.getNotificationsPreferences().replaceCommonAnchorTags(body, user);
            body = body.replaceAll("USER_LASTNAME", user.getLastname());
            String requestLink = TurbineUtils.GetFullServerPath() + "/app/action/DisplaySearchAction" + "/search_id/" + search_id;
            String requestLinkFull = "<a href=\"" + requestLink + "\">this link</a>";

            body = body.replaceAll("REQUEST_LINK", requestLinkFull);
            body = insertSenderMessage(body, msg);
            Date date = Calendar.getInstance().getTime();
            String dateString = TurbineUtils.GetInstance().formatDateTime(date);
            body = body.replaceAll("TIME_SENT", dateString);
            String helpContact = "<a href=\"mailto:" + XDAT.getNotificationsPreferences().getHelpContactInfo() + "\">" + TurbineUtils.GetSystemName()+ " help</a>";
            body = body.replaceAll("HELP_CONTACT", helpContact);

            return body;
        } catch (Exception e) {
            logger.error("",e);
            return "error";
        }
    }

    /**
     * Puts the sender's message into the email template as text: it is escaped as HTML, and $ and \ in it are copied
     * as they are.
     */
    private static String insertSenderMessage(final String body, final String message) {
        return body.replaceAll("SENDER_MESSAGE", Matcher.quoteReplacement(StringEscapeUtils.escapeHtml4(StringUtils.defaultString(message))));
    }

    private static final String NO_RECIPIENTS = "Enter the email address of at least one recipient.";
}
