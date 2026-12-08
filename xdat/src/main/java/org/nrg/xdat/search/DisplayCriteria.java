/*
 * core: org.nrg.xdat.search.DisplayCriteria
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.search;

import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.display.DisplayField;
import org.nrg.xdat.display.DisplayManager;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xdat.schema.SchemaElement;
import org.nrg.xdat.security.PermissionCriteriaI;
import org.nrg.xft.db.DBAction;
import org.nrg.xft.db.PoolDBUtils;
import org.nrg.xft.exception.InvalidValueException;
import org.nrg.xft.search.QueryOrganizerI;
import org.nrg.xft.search.SQLClause;
import org.nrg.xft.search.SearchSqlValidator;
import org.nrg.xft.utils.XftStringUtils;

import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * @author Tim
 */
public class DisplayCriteria implements SQLClause {

    private String element        = null;
    private String field          = null;
    private Object o              = null;
    private String comparisonType = "=";
    private String where_value    = null;

    private boolean overrideDataFormatting = false;
    private static final String TIME_DATATYPE = "TIME";

    /**
     * A time value as {@link #castValue(String, String, boolean)} writes it: a quoted string, in which the only quote
     * marks are doubled ones, cast to TIME.
     */
    private static final Pattern TIME_CAST = Pattern.compile("'([^']|'')*'::" + TIME_DATATYPE, Pattern.CASE_INSENSITIVE);

    public String getSQLClause() throws Exception {
        StringBuilder where = new StringBuilder(" (");
        SchemaElement e     = SchemaElement.GetElement(getElement());
        DisplayField  df    = e.getDisplayField(getField());

        where.append(DisplayManager.DISPLAY_FIELDS_VIEW).append(e.getSQLName());
        where.append(".").append(df.getId()).append(" ").append(getComparisonType()).append(" ");
        if (overrideDataFormatting) {
            where.append(getValue().toString());
        } else if (df.needsSQLQuotes()) {
            where.append("'").append(getValue()).append("'");
        } else {
            where.append(unquotedValue(getValue() == null ? null : getValue().toString()));
        }
        where.append(")");
        return where.toString();
    }

    /**
     * Checks a value that is about to go into the SQL with no quotes around it. The database reads an unquoted value
     * as SQL, so it has to be a number, a boolean or NULL, or a time that {@link #castValue(String, String, boolean)}
     * has already quoted. The fields that are not quoted are the numeric, boolean and time display fields.
     *
     * @param value The value to check.
     *
     * @return The value to put in the SQL.
     *
     * @throws InvalidSearchException When the value is none of those.
     */
    static String unquotedValue(final String value) {
        final String trimmed = StringUtils.trimToEmpty(value);
        if (SearchSqlValidator.isNumericLiteral(trimmed) || TIME_CAST.matcher(trimmed).matches()) {
            return trimmed;
        }
        if (StringUtils.equalsAnyIgnoreCase(trimmed, "TRUE", "FALSE", "NULL")) {
            return trimmed.toUpperCase();
        }
        throw new InvalidSearchException("Invalid search value (" + StringUtils.abbreviate(trimmed, 40) + "): this field takes a number.");
    }

    private String getSQLContent(DisplayField df, QueryOrganizerI qo) throws Exception {
        if (StringUtils.isBlank(getWhere_value())) {
            return df.getSQLContent(qo);
        }
        final String xmlPath = getElementName() + ".SUBQUERYFIELD_" + field + "." + getWhere_value();
        if (qo instanceof QueryOrganizer) {
            final String alias = ((QueryOrganizer) qo).getSubqueryFieldAlias(xmlPath);
            if (StringUtils.isNotBlank(alias)) {
                return alias;
            }
        }
        if (!StringUtils.equals(getElementName(), qo.getRootElement().getFullXMLName())) {
            final String translated = qo.translateStandardizedPath(xmlPath);
            if (StringUtils.isNotBlank(translated)) {
                return translated;
            }
        }
        return XftStringUtils.createSubqueryFieldAlias(field, getWhere_value());
    }

    public String getSQLClause(QueryOrganizerI qo) throws Exception {
        if (qo == null) {
            return getSQLClause();
        }
        StringBuilder where = new StringBuilder(" (");
        SchemaElement e     = SchemaElement.GetElement(getElement());
        DisplayField  df    = e.getDisplayField(getField());

        String v = "";
        if (getValue() != null) {
            v = getValue().toString();
        }
        if (overrideDataFormatting) {
            String tCT = getComparisonType().trim().toUpperCase();
            String tV  = (String) getValue();
            if (tV != null) {
                tV = tV.trim().toUpperCase();
                if ((tCT.equals("IS NULL")) || (tCT.equals("IS") && tV.equals("NULL"))) {
                    if (df.needsSQLEmptyQuotes()) {
                        where.append(" (").append(getSQLContent(df, qo)).append(" IS NULL OR ").append(getSQLContent(df, qo)).append("='')");
                    } else {
                        where.append(" (").append(getSQLContent(df, qo)).append(" IS NULL)");
                    }
                } else if ((tCT.equals("IS NOT NULL")) || (tCT.equals("IS NOT") && tV.equals("NULL")) || (tCT.equals("IS") && tV.equals("NOT NULL"))) {
                    if (df.needsSQLEmptyQuotes()) {
                        where.append(" NOT(").append(getSQLContent(df, qo)).append(" IS NULL OR ").append(getSQLContent(df, qo)).append("='')");
                    } else {
                        where.append(" NOT(").append(getSQLContent(df, qo)).append(" IS NULL)");
                    }
                } else {
                    where.append(getSQLContent(df, qo)).append(" ").append(getComparisonType()).append(" ").append(getValue().toString());
                }
            }
        } else {
            if (!getComparisonType().contains("LIKE")) {
                where.append(handleValues(v, df, qo, df.needsSQLQuotes()));
            } else {
                where.append(" LOWER(").append(getSQLContent(df, qo)).append(") ");
                where.append(" ").append(getComparisonType()).append(" ");
                where.append(" LOWER('").append(getValue().toString()).append("') ");
            }
        }
        where.append(")");
        return where.toString();
    }

    private String handleValues(final String valuePassed, final DisplayField displayField, final QueryOrganizerI organizer, final boolean needsQuotes) throws Exception {
        final String comparisonType = getComparisonType().trim();
        final String sqlContent     = getSQLContent(displayField, organizer);
        final String value = castValue(displayField.getDataType(), valuePassed, needsQuotes);
        if (StringUtils.isBlank(value) && StringUtils.equals(comparisonType, "=")) {
            final String where = sqlContent + " IS NULL";
            return displayField.needsSQLEmptyQuotes()
                   ? String.join(" ", where, "OR", sqlContent, comparisonType + "''")
                   : where;
        }
        if (comparisonType.equals("!=")) {
            StringBuilder where = new StringBuilder();
            where.append("(");
            where.append(sqlContent);
            where.append(" ").append(getComparisonType()).append(" ");
            if (needsQuotes) {
                where.append("'").append(value).append("'");
            } else {
                where.append(unquotedValue(value));
            }
            where.append(" OR ");
            where.append(sqlContent);
            where.append(" IS NULL)");
            return where.toString();
        } else if (value.trim().equals("*")) {
            return " (" + sqlContent + " IS NOT NULL)";
        } else if (comparisonType.equals("IN")) {
            StringBuilder values = new StringBuilder();
            String[]      tokens = value.split(",(?=([^\"]*\"[^\"]*\")*[^\"]*$)");
            StringUtils.stripAll(tokens, "'\"");
            int c = 0;
            for (String t : tokens) {
                if (c++ > 0) {
                    values.append(",");
                }
                if (!PoolDBUtils.HackCheck(t)) {
                    final String tCasted = castValue(displayField.getDataType(), t, needsQuotes);
                    if (needsQuotes) {
                        values.append("'").append(t).append("'");
                    } else {
                        values.append(unquotedValue(tCasted));
                    }
                }
            }
            return " (" + sqlContent + " IN (" + values + "))";
        } else if (comparisonType.equals("BETWEEN")) {
            int and = valuePassed.toUpperCase().indexOf(" AND ");
            if (and == -1) {
                throw new InvalidValueException("BETWEEN clauses require an AND to separate values");
            }

            final String v1 = StringUtils.strip(valuePassed.substring(0, and), "'\"");
            final String v2 = StringUtils.strip(valuePassed.substring(and + 5), "'\"");

            if (PoolDBUtils.HackCheck(v1) || PoolDBUtils.HackCheck(v2)) {
                throw new InvalidValueException("Invalid BETWEEN values");
            }
            return " (" + sqlContent + " BETWEEN '" + v1 + "' AND '" + v2 + "')"; //it appears to be OK to use quotes here even with numeric data
        } else {
            if (PoolDBUtils.HackCheck(value)) {
                throw new InvalidValueException("Invalid BETWEEN values");
            }
            return String.join(" ", sqlContent, getComparisonType(), needsQuotes ? "'" + value + "'" : unquotedValue(value));
        }
    }

    private String castValue(final String displayFieldType, final String userValue, final boolean needsQuotes) {
        if (StringUtils.isBlank(userValue) || needsQuotes) {
            return userValue;
        }
        String adjustedValue = userValue;
        if (displayFieldType.equalsIgnoreCase(TIME_DATATYPE) && userValue.toUpperCase().indexOf("::"+TIME_DATATYPE) == -1) {
            adjustedValue = "%s%s%s".formatted("'", userValue, "'::" + TIME_DATATYPE);
        }
        return adjustedValue;
    }

    List<Object[]> schemaFields = null;

    @SuppressWarnings("unchecked")
    public ArrayList getSchemaFields() throws Exception {
        if (schemaFields == null) {
            SchemaElement e  = SchemaElement.GetElement(getElement());
            DisplayField  df = e.getDisplayField(getField());

            schemaFields = df.getSchemaFields();
        }
        return new ArrayList(schemaFields);
    }

    public ArrayList<DisplayCriteria> getSubQueries() throws Exception {
        ArrayList<DisplayCriteria> al = new ArrayList<>();
        if (getWhere_value() != null) {
            al.add(this);
        }
        return al;
    }

    public String getElementName() {
        return element;
    }

    /**
     * Gets the field to which the display criteria applies.
     *
     * @return The field to which the display criteria applies.
     */
    public String getField() {
        return field;
    }

    public void setSearchFieldByDisplayField(String elementName, String fieldId) {
        field   = fieldId;
        element = elementName;
    }

    /**
     * Sets the value for the display criteria.
     *
     * @param value     The value to set.
     * @param hackCheck Whether the value should be run through the {@link PoolDBUtils#HackCheck(String)} test.
     *
     * @throws Exception When an error occurs.
     */
    public void setValue(Object value, boolean hackCheck) throws Exception {
        if (value instanceof String temp) {
            // A value the check refuses fails the search as a refused search, and the site administrator is told, as
            // for any other criterion.
            hackCheck(temp, hackCheck);

            if (!comparisonType.contains("LIKE")) {
                value = XftStringUtils.CleanForSQLValue(temp);
            } else {
                // Backslash is used as an escape character for both the LIKE clause and for sql strings in general,
                // so we need to double escape them here.
                value = StringUtils.replace(XftStringUtils.CleanForSQLValue(temp), "\\\\", "\\\\\\\\");
            }
        }
        o = value;
    }

    /**
     * Gets the value for the display criteria.
     *
     * @return The value for the display criteria.
     */
    public Object getValue() {
        return o;
    }

    /**
     * Gets the element for the display criteria.
     *
     * @return The element for the display criteria.
     */
    public String getElement() {
        return element;
    }

    /**
     * Gets the comparison type for the display criteria.
     *
     * @return The comparison type for the display criteria.
     */
    public String getComparisonType() {
        return comparisonType;
    }

    /**
     * Sets the comparison type for the display criteria. The comparison goes into the SQL as it is written, so it
     * has to be one of the operators {@link SearchSqlValidator} knows.
     *
     * @param comparisonType The comparison type for the display criteria.
     *
     * @throws org.nrg.xdat.exceptions.InvalidSearchException When the comparison is not a known operator.
     */
    public void setComparisonType(String comparisonType) {
        this.comparisonType = SearchSqlValidator.requireKnownOperator(comparisonType);
    }

    public int numClauses() {
        return 1;
    }

    public static DisplayCriteria addCriteria(String element, String displayField, String comparisonType, Object value) throws Exception {
        DisplayCriteria dc = new DisplayCriteria();
        if (displayField.contains("=")) {
            dc.setWhere_value(displayField.substring(displayField.indexOf("=") + 1));
            displayField = displayField.substring(0, displayField.indexOf("="));
        }
        dc.setSearchFieldByDisplayField(element, displayField);
        dc.setComparisonType(comparisonType);
        dc.setValue(value, true);
        return dc;
    }

    /**
     * @return Returns the overrideDataFormatting.
     */
    public boolean isOverrideDataFormatting() {
        return overrideDataFormatting;
    }

    /**
     * @param overrideDataFormatting The overrideDataFormatting to set.
     */
    public void setOverrideDataFormatting(boolean overrideDataFormatting) {
        this.overrideDataFormatting = overrideDataFormatting;
    }

    public String getWhere_value() {
        return where_value;
    }

    public void setWhere_value(String where_value) {
        this.where_value = where_value;
    }

    public static SQLClause buildCriteria(SchemaElement root, PermissionCriteriaI c) throws Exception {
        final DisplayField df = root.getDisplayFieldForXMLPath(c.getField());
        if (df == null || !df.generatedFor.equals("")) {
            final ElementCriteria ec = new ElementCriteria();
            ec.setFieldWXMLPath(c.getField());
            ec.setValue(c.getFieldValue());
            return ec;
        } else {
            final DisplayCriteria newC = new DisplayCriteria();
            newC.setSearchFieldByDisplayField(root.getFullXMLName(), df.getId());
            newC.setValue(c.getFieldValue(), false);
            return newC;
        }
    }

    /***
     * Used to templatize query for Prepared Statements
     * @param tracker
     * @return
     * @throws Exception
     */
    public SQLClause templatizeQuery(ValueTracker tracker) throws Exception{
        DisplayCriteria copy = new DisplayCriteria();
        copy.element = element;
        copy.field = field;
        copy.comparisonType = comparisonType;
        copy.overrideDataFormatting = true;
        copy.schemaFields = schemaFields;

        SchemaElement e = SchemaElement.GetElement(getElement());
        DisplayField df = e.getDisplayField(getField());

        copy.o = tracker.trackValue(o,DBAction.TypeParser(o,df.getDataType(),false));

        copy.where_value = tracker.trackValue(where_value, Types.VARCHAR);

        return copy;
    }
}

