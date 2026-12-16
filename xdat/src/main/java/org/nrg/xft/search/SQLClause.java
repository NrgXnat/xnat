/*
 * core: org.nrg.xft.search.SQLClause
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.search;

import java.util.ArrayList;
import java.util.Map;

import com.google.common.collect.Maps;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringEscapeUtils;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xdat.search.DisplayCriteria;
import org.nrg.xdat.turbine.utils.AdminUtils;
import org.nrg.xft.db.PoolDBUtils;
import org.slf4j.LoggerFactory;

/**
 * @author Tim
 */
public interface SQLClause {

		public static final String _CLOSE = "}";
	  public static final String _OPEN = "${";

    String getElementName();

    String getSQLClause(QueryOrganizerI qo) throws Exception;

    @SuppressWarnings("rawtypes")
    ArrayList getSchemaFields() throws Exception;

    ArrayList<DisplayCriteria> getSubQueries() throws Exception;

    int numClauses();
    default void hackCheck(final String value) throws Exception {
        hackCheck(value, true);
    }

    default void hackCheck(final String value, final boolean hackCheck) throws Exception {
        if (hackCheck && PoolDBUtils.HackCheck(value)) {
            alertSiteAdministrator(value);
            // A refused value fails the search: code that catches other exceptions and leaves the criterion out lets
            // this one through, so a query never runs without a condition its caller asked for.
            throw new InvalidSearchException("Invalid search value (" + StringUtils.abbreviate(value, 40) + ")");
        }
    }

    /**
     * Tells the site administrator, when email is on, about a value the value check refused. The message's template is
     * filled in literally, with the value as text, and nothing that goes wrong here keeps the value from being refused.
     *
     * @param value The refused value.
     */
    private static void alertSiteAdministrator(final String value) {
        try {
            if (XDAT.getNotificationsPreferences().getSmtpEnabled()) {
                final String body = StringUtils.replaceEach(XDAT.getNotificationsPreferences().getEmailMessageUnauthorizedDataAttempt(),
                                                            new String[]{"TYPE", "USER_DETAILS"},
                                                            new String[]{"VALUE: " + StringEscapeUtils.escapeHtml4(value), ""});
                AdminUtils.sendAdminEmail("Possible SQL Injection Attempt", body);
            }
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(SQLClause.class).warn("Couldn't tell the site administrator about a refused search value", e);
        }
    }

    class ParamValue
	{
		private Object value;
		private int type;

		public ParamValue(Object v, int t){
			value=v;
			type=t;
		}

		public Object getValue(){
			return value;
		}

		public int getType(){
			return type;
		}
	}

	class ValueTracker
	{
		private Map<String,ParamValue> values= Maps.newHashMap();

		public Map<String,ParamValue> getValues(){
			return values;
		}

		public String trackValue(Object v, int type){
			return trackValue(new ParamValue(v,type));
		}

		public String trackValue(ParamValue pv){
			String key= _OPEN +values.size()+ _CLOSE;
			values.put(key,pv);
			return key;
		}
	}
	    
	public SQLClause templatizeQuery(ValueTracker tracker) throws Exception;
}

