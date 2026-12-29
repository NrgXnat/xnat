/*
 * core: org.nrg.xft.search.SearchCriteria
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */


package org.nrg.xft.search;

import java.sql.Timestamp;
import java.sql.Types;
import java.text.ParseException;
import java.util.Date;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.builder.EqualsBuilder;
import org.apache.commons.lang3.builder.HashCodeBuilder;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xdat.search.DisplayCriteria;
import org.nrg.xdat.security.PermissionCriteriaI;
import org.nrg.xft.XFT;
import org.nrg.xft.db.DBAction;
import org.nrg.xft.db.ViewManager;
import org.nrg.xft.exception.ElementNotFoundException;
import org.nrg.xft.exception.FieldNotFoundException;
import org.nrg.xft.exception.InvalidValueException;
import org.nrg.xft.exception.XFTInitException;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperElement;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperField;
import org.nrg.xft.utils.DateUtils;
import org.nrg.xft.utils.XftStringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
public class SearchCriteria implements SQLClause {
    private static final Supplier<InvalidSearchException> NO_VALUE_SET_EXCEPTION_SUPPLIER = () -> new InvalidSearchException("You must specify a value before getting the SQL for this search, but value is currently null");
    private static final Pattern                          RANGE_SEPARATOR                 = Pattern.compile("\\s+AND\\s+", Pattern.CASE_INSENSITIVE);

    private String              elementName        = "";
    private String              xmlPath            = "";
    private String              field_name         = "";
    private Object              value              = "";
    private String              comparison_type    = "=";
    private GenericWrapperField field              = null;
    private String              cleanedType        = "";
    private boolean             overrideFormatting = false;

    /**
     * @return Returns the overrideFormatting.
     */
    public boolean overrideFormatting() {
        return overrideFormatting;
    }

    /**
     * @param overrideFormatting The overrideFormatting to set.
     */
    public void setOverrideFormatting(boolean overrideFormatting) {
        this.overrideFormatting = overrideFormatting;
    }

    public String getSQLClause() throws Exception {
        final boolean comparisonContainsLike = StringUtils.containsIgnoreCase(getComparison_type().trim(), "like");
        if(comparisonContainsLike){
            //Necessary to support PreparedStatement execution
            return String.join(""," (", "LOWER(",getField_name(),") ", getComparison_type(), " LOWER(", (overrideFormatting ? (String) getValue() : valueToDB()), ") ", ")");
        }else{
            return String.join(""," (" ,getField_name(), getComparison_type(), (overrideFormatting ? (String) getValue() : formattedValue(getComparison_type())), ")");
        }
    }

    public String getSQLClause(QueryOrganizerI qo) throws Exception {
        if (qo == null) {
            return getSQLClause();
        }
        final String  translatedXMLPath      = qo.translateXMLPath(getXMLPath()).trim();
        final String  comparisonType         = getComparison_type().trim();
        final boolean comparisonContainsLike = StringUtils.containsIgnoreCase(comparisonType, "like");
        if (overrideFormatting) {
            final String value = Optional.ofNullable(getValue()).orElseThrow(NO_VALUE_SET_EXCEPTION_SUPPLIER).toString().trim();
            if (comparisonContainsLike) {
                return " (" + Stream.of(" LOWER(",translatedXMLPath,") ", comparisonType, " LOWER(",value,") ").map(String::trim).collect(Collectors.joining(" ")) + ")";
            }
            if (StringUtils.equalsIgnoreCase(comparisonType, "IS NULL") ||
                StringUtils.equalsIgnoreCase(comparisonType, "IS") && StringUtils.equalsIgnoreCase(value, "NULL")) {
                return StringUtils.equalsIgnoreCase("string", getCleanedType())
                       ? " (" + translatedXMLPath + " IS NULL OR " + translatedXMLPath + "='')"
                       : " (" + translatedXMLPath + " IS NULL) ";
            }
            if (StringUtils.equalsIgnoreCase(comparisonType, "IS NOT NULL") ||
                StringUtils.equalsIgnoreCase(comparisonType, "IS NOT") && StringUtils.equalsIgnoreCase(value, "NULL") ||
                StringUtils.equalsIgnoreCase(comparisonType, "IS") && StringUtils.equalsIgnoreCase(value, "NOT NULL")) {
                return StringUtils.equalsIgnoreCase("string", getCleanedType())
                       ? " NOT(" + translatedXMLPath + " IS NULL OR " + translatedXMLPath + "='')"
                       : " NOT(" + translatedXMLPath + " IS NULL) ";
            }
            return " (" + String.join(" ", translatedXMLPath, comparisonType, value) + ")";
        }
        final String value;
        try {
            value = StringUtils.trim(formattedValue(comparisonType));
        } catch (InvalidSearchException e) {
            // On a numeric field "*" asks for any value. It isn't a number, so it is recognised here and not
            // formatted.
            if (!comparisonContainsLike && getValue() != null && StringUtils.equals(getValue().toString().trim(), "*")) {
                return " (" + translatedXMLPath + " IS NOT NULL)";
            }
            throw e;
        }
        if (comparisonContainsLike) {
            final String comparisonValue = StringUtils.lowerCase("'%" + StringUtils.stripEnd(StringUtils.stripStart(StringUtils.replace(valueToDB(), "*", "%"), "'%"), "'%") + "%'");
            return " (LOWER(" + translatedXMLPath + ") " + comparisonType + " LOWER(" + comparisonValue + "))";
        }
        if (StringUtils.isBlank(value) && comparisonType.equals("=")) {
            return translatedXMLPath + " IS NULL OR " + translatedXMLPath + " " + comparisonType + "''";
        }
        if (StringUtils.equals(value, "*")) {
            return " (" + translatedXMLPath + " IS NOT NULL)";
        }
        return " (" + translatedXMLPath + " " + comparisonType.trim() + " " + value + ")";
    }

    public SearchCriteria() {
    }

    /**
     * Populates the field, field_name, cleanedType, and value properties.
     *
     * @param f The search field to set.
     * @param v The search value to set.
     */
    public SearchCriteria(GenericWrapperField f, Object v) throws Exception {
        field   = f;
        xmlPath = f.getXMLPathString(f.getParentElement().getFullXMLName());
        setValue(v);
        field_name  = f.getSQLName();
        cleanedType = f.getXMLType().getLocalType();
    }

    /**
     * cleaned data type (i.e. string, integer, etc.) This is used to define the format of the
     * value in the SQL WHERE clause (i.e. if it needs quotes).
     *
     * @return The cleaned type.
     */
    public String getCleanedType() {
        return cleanedType;
    }

    /**
     * =,&#60;,&#60;=,&#62;,&#62;=
     *
     * @return The comparison type.
     */
    public String getComparison_type() {
        return comparison_type;
    }

    /**
     * corresponding GenericWrapperField (can be null)
     *
     * @return The field.
     */
    public GenericWrapperField getField() {
        return field;
    }

    /**
     * exact sql name to use in the where clause.
     *
     * @return The field name.
     */
    public String getField_name() {
        return field_name;
    }

    /**
     * value to search for
     *
     * @return The value to search for.
     */
    public Object getValue() {
        return value;
    }

    /**
     * cleaned data type (i.e. string, integer, etc.) This is used to define the format of the
     * value in the SQL WHERE clause (i.e. if it needs quotes).
     *
     * @param string The cleaned type to set.
     */
    public void setCleanedType(String string) {
        cleanedType = string;
    }

    /**
     * =,&#60;,&#60;=,&#62;,&#62;=
     *
     * <p>The comparison goes into the SQL as it is written, so it has to be one of the operators
     * {@link SearchSqlValidator} knows.</p>
     *
     * @param string The comparison type to set.
     *
     * @throws InvalidSearchException When the comparison is not a known operator.
     */
    public void setComparison_type(String string) {
        comparison_type = SearchSqlValidator.requireKnownOperator(string);
    }

    /**
     * corresponding GenericWrapperField (can be null)
     *
     * @param field The field to set.
     */
    public void setField(GenericWrapperField field) {
        this.field = field;
    }

    /**
     * exact sql name to use in the where clause.
     *
     * @param string The field name to set.
     */
    public void setField_name(String string) {
        field_name = string;
    }

    /**
     * value to search for.
     *
     * @param value The value to set for searching.
     *
     * @throws Exception When an error occurs.
     */
    public void setValue(final Object value) throws Exception {
        final String temp;
        if (value == null) {
            this.value = null;
        } else {
            if(value instanceof Date date){
                //Timestamp type must be hardcoded for PrepraredStatement execution
                this.value = new Timestamp(date.getTime());
            }else{
                temp = value instanceof String s ? s : value.toString();
                hackCheck(temp);
                this.value = temp.contains("'") ? XftStringUtils.CleanForSQLValue(temp) : temp;
            }
        }
    }

    /**
     * Sets a value to search for that is itself about to be stored, to find the row that already holds it. A save
     * doubles each backslash, so the search has to as well.
     *
     * @param value The value as it was given to the item.
     *
     * @throws Exception When an error occurs.
     */
    public void setValueToStore(final Object value) throws Exception {
        setValue(value);
        if (value != null && !(value instanceof Date)) {
            this.value = XftStringUtils.CleanForSQLValue(value.toString());
        }
    }

    /**
     * Parse the value using the cleanedType to output the correct format for SQL/
     *
     * @return The SQL-formatted value.
     *
     * @throws InvalidSearchException When the value can't be used with the field's type, such as text for a numeric
     *                                field.
     */
    public String valueToDB() {
        return valueToDB(getValue());
    }

    /**
     * Formats the value for the comparison it goes with. A BETWEEN value is two values joined by AND, and an IN value
     * is a list of values separated by commas, with or without parentheses around it. Each of those values is
     * formatted for the field's type on its own, as a single value is, so a numeric field still takes only numbers.
     *
     * @param comparisonType The comparison the value goes with.
     *
     * @return The SQL-formatted value.
     *
     * @throws InvalidSearchException When a value can't be used with the field's type, or a BETWEEN or IN value is not
     *                                in that form.
     */
    String formattedValue(final String comparisonType) {
        switch (SearchSqlValidator.normalizeOperator(comparisonType)) {
            case "BETWEEN":
            case "NOT BETWEEN":
                return rangeToDB();
            case "IN":
            case "NOT IN":
                return listToDB();
            default:
                return valueToDB();
        }
    }

    private String rangeToDB() {
        final String[] ends = RANGE_SEPARATOR.split(asWritten(), -1);
        if (ends.length != 2 || StringUtils.isAnyBlank(ends)) {
            throw new InvalidSearchException("Invalid search value for " + getXMLPath() + ": BETWEEN takes two values joined by AND.");
        }
        return valueToDB(unquoted(ends[0])) + " AND " + valueToDB(unquoted(ends[1]));
    }

    private String listToDB() {
        final String       list   = asWritten();
        final List<String> values = listItems(list.startsWith("(") && list.endsWith(")") ? list.substring(1, list.length() - 1) : list);
        if (values.stream().anyMatch(StringUtils::isBlank)) {
            throw new InvalidSearchException("Invalid search value for " + getXMLPath() + ": IN takes values separated by commas.");
        }
        return values.stream().map(this::valueToDB).collect(Collectors.joining(", ", "(", ")"));
    }

    /**
     * The value as the caller wrote it. {@link #setValue(Object)} doubles every quote mark in a value that has one;
     * undoing that lets a BETWEEN or IN value be split at its own quote marks. Each part is then formatted, and quoted
     * again, by {@link #valueToDB(Object)}.
     */
    private String asWritten() {
        return StringUtils.replace(StringUtils.trimToEmpty(Objects.toString(getValue(), "")), "''", "'");
    }

    /**
     * Splits an IN list at its commas. A value may be put between single or double quote marks, and then holds commas
     * of its own; a doubled quote mark inside it stands for one, and it ends at a matching quote mark that is followed
     * by a comma or by the end of the list. A value without quote marks around it is taken as it is, apostrophes and
     * all.
     *
     * @param list The values, without the parentheses around them.
     *
     * @return The values, each without the quote marks around it.
     *
     * @throws InvalidSearchException When a quoted value has no closing quote mark.
     */
    private List<String> listItems(final String list) {
        final List<String> items  = new ArrayList<>();
        final int          length = list.length();
        int                index  = 0;
        while (true) {
            while (index < length && Character.isWhitespace(list.charAt(index))) {
                index++;
            }
            if (index < length && (list.charAt(index) == '\'' || list.charAt(index) == '"')) {
                final char quote = list.charAt(index);
                int        close = -1;
                int        next  = length;
                for (int scan = index + 1; scan < length && close < 0; scan++) {
                    if (list.charAt(scan) == quote && scan + 1 < length && list.charAt(scan + 1) == quote) {
                        // A doubled quote mark is one quote mark inside the value.
                        scan++;
                    } else if (list.charAt(scan) == quote) {
                        int after = scan + 1;
                        while (after < length && Character.isWhitespace(list.charAt(after))) {
                            after++;
                        }
                        if (after == length || list.charAt(after) == ',') {
                            close = scan;
                            next = after;
                        }
                    }
                }
                if (close < 0) {
                    throw new InvalidSearchException("Invalid search value for " + getXMLPath() + ": a quoted value in the IN list has no closing quote mark.");
                }
                items.add(StringUtils.replace(list.substring(index + 1, close), String.valueOf(quote) + quote, String.valueOf(quote)));
                if (next == length) {
                    return items;
                }
                index = next + 1;
            } else {
                final int comma = list.indexOf(',', index);
                items.add(list.substring(index, comma < 0 ? length : comma).trim());
                if (comma < 0) {
                    return items;
                }
                index = comma + 1;
            }
        }
    }

    /**
     * One end of a BETWEEN without the quote marks around it. The field's type decides whether it is quoted.
     */
    private static String unquoted(final String value) {
        return StringUtils.strip(value.trim(), "'\"");
    }

    private String valueToDB(final Object value) {
        if (value == null) {
            return null;
        }
        try {
            return field != null && StringUtils.equalsIgnoreCase(field.getWrapped().getRule().getBaseType(), "xs:anyURI")
                   ? DBAction.ValueParser(value, "anyURI", true)
                   : DBAction.ValueParser(value, getCleanedType(), true);
        } catch (InvalidValueException e) {
            throw new InvalidSearchException("Invalid search value for " + getXMLPath() + ": " + e.getMessage());
        }
    }

    /**
     * Uses an XMLName Dot-Syntax to specify what field within an element is to be searched on.
     * (i.e. MrSession.Experiment.ExptDate)
     *
     * @param field The field to set for searching.
     *
     * @throws XFTInitException         When an error occurs in XFT.
     * @throws ElementNotFoundException When a specified element isn't found on the object.
     * @throws FieldNotFoundException   When a specified field isn't found on the object.
     */
    public void setFieldWXMLPath(String field) throws ElementNotFoundException, XFTInitException, FieldNotFoundException {
        xmlPath = XftStringUtils.StandardizeXMLPath(field);
        String                rootElement = XftStringUtils.GetRootElementName(field);
        GenericWrapperElement root        = GenericWrapperElement.GetElement(rootElement);
        setElementName(root.getFullXMLName());
        field = root.getFullXMLName() + xmlPath.substring(xmlPath.indexOf(XFT.PATH_SEPARATOR));
        GenericWrapperField f = GenericWrapperElement.GetFieldForXMLPath(field);

        String temp = ViewManager.GetViewColumnName(root, field);

        setField_name(temp);
        assert f != null;
        if (f.isReference()) {
            GenericWrapperElement gwe = ((GenericWrapperElement) f.getReferenceElement());
            for (final GenericWrapperField gwf : gwe.getAllPrimaryKeys()) {
                setCleanedType(gwf.getXMLType().getLocalType());
                break;
            }
        } else {
            setCleanedType(f.getXMLType().getLocalType());
        }

    }

    public String getXMLPath() {
        if (xmlPath.equalsIgnoreCase("")) {
            xmlPath = getElementName() + XFT.PATH_SEPARATOR + getField_name();
        }
        return xmlPath;
    }

    public int numClauses() {
        return 1;
    }

    /**
     * @return Returns the elementName.
     */
    public String getElementName() {
        return elementName;
    }

    /**
     * @param elementName The elementName to set.
     */
    public void setElementName(String elementName) {
        this.elementName = elementName;
    }

    @Override
    public String toString() {
        try {
            return getSQLClause();
        } catch (Exception e) {
            return "error";
        }
    }

    @Override
    public boolean equals(final Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof SearchCriteria)) {
            return false;
        }

        final SearchCriteria that = (SearchCriteria) other;

        return new EqualsBuilder()
                .append(overrideFormatting, that.overrideFormatting)
                .append(getElementName(), that.getElementName())
                .append(xmlPath, that.xmlPath)
                .append(getField_name(), that.getField_name())
                .append(getValue(), that.getValue())
                .append(getComparison_type(), that.getComparison_type())
                .append(getField(), that.getField())
                .append(getCleanedType(), that.getCleanedType())
                .isEquals();
    }

    @Override
    public int hashCode() {
        return new HashCodeBuilder(17, 37)
                .append(getElementName())
                .append(xmlPath)
                .append(getField_name())
                .append(getValue())
                .append(getComparison_type())
                .append(getField())
                .append(getCleanedType())
                .append(overrideFormatting)
                .toHashCode();
    }

    @SuppressWarnings("rawtypes")
    public ArrayList getSchemaFields() {
        ArrayList al = new ArrayList();
        Object[]  o  = new Object[2];
        o[0] = getXMLPath();
        o[1] = getField();
        //noinspection unchecked
        al.add(o);
        return al;
    }

    @SuppressWarnings("RedundantThrows")
    public ArrayList<DisplayCriteria> getSubQueries() throws Exception {
        return new ArrayList<>();
    }

    public static SearchCriteria buildCriteria(PermissionCriteriaI c) {
        final SearchCriteria newC = new SearchCriteria();
        try {
            newC.setFieldWXMLPath(c.getField());
            newC.setValue(c.getFieldValue());
        } catch (Exception e) {
            log.error("", e);
        }

        return newC;
    }

    /*****************************************
     * Used to parse out parameters for Prepared Statement execution
     *
     * @param tracker
     * @return
     * @throws InvalidValueException
     */
    public SQLClause templatizeQuery(ValueTracker tracker) throws InvalidValueException {
        SearchCriteria copy = new SearchCriteria();
        copy.comparison_type=(this.comparison_type);
        copy.cleanedType=(this.cleanedType);
        copy.elementName=(elementName);
        copy.field=(field);
        copy.field_name=(field_name);
        copy.overrideFormatting=(true);
        copy.xmlPath=this.xmlPath;

        // "col IS NULL" must stay literal SQL: a parameter after IS ("col IS ?") is a syntax error. Only these fixed
        // keywords go into it, never the criterion's own value.
        final String nullTest = getNullTest();
        if (nullTest != null) {
            copy.comparison_type = " IS ";
            copy.value = nullTest;
            return copy;
        }
        if (SearchSqlValidator.normalizeOperator(comparison_type).equals("IS NOT") && value instanceof String string && SearchSqlValidator.normalizeOperator(string).equals("NOT NULL")) {
            // As a parameter this would be "col IS NOT ?", which PostgreSQL can't parse, and it has no clear meaning.
            throw new InvalidValueException("IS NOT can't be combined with NOT NULL. Use IS NULL or IS NOT NULL.");
        }

        if(StringUtils.equals(getCleanedType(),"dateTime") && value instanceof String string){
            try {
                value = DateUtils.parseDateTime(string);
            } catch (ParseException e) {
                log.error("");
            }
        }

        // The value's quotes are doubled for use in SQL text. A parameter is compared as it is, so it needs them single.
        final Object parameter = value instanceof String text ? StringUtils.replace(text, "''", "'") : value;
        final Boolean flag = DBAction.BOOLEAN.equalsIgnoreCase(getCleanedType()) ? toFlag(parameter) : null;
        // A boolean field is an integer column of ones and zeros, which PostgreSQL doesn't compare with a boolean.
        copy.value = flag != null
                     ? tracker.trackValue(flag ? 1 : 0, Types.INTEGER)
                     : tracker.trackValue(parameter, DBAction.TypeParser(parameter, this.getCleanedType(), false));

        return copy;
    }

    /** Reads true, false, 1 or 0. Anything else gives null. */
    private static Boolean toFlag(final Object value) {
        return switch (StringUtils.lowerCase(StringUtils.trim(Objects.toString(value, "")))) {
            case "true", "1" -> Boolean.TRUE;
            case "false", "0" -> Boolean.FALSE;
            default -> null;
        };
    }

    /**
     * Gets what this criterion tests for if it is an IS NULL / IS NOT NULL test, either as the comparison itself or as
     * IS / IS NOT with the literal value NULL, or IS with NOT NULL (as built by {@link org.nrg.xft.XFTItem} for null
     * fields). Those are rendered as SQL keywords by {@link #getSQLClause(QueryOrganizerI)} and must not be turned into
     * prepared statement parameters.
     *
     * @return <b>NULL</b> or <b>NOT NULL</b>, or null when this isn't a null test.
     */
    private String getNullTest() {
        final String literal = value instanceof String string ? SearchSqlValidator.normalizeOperator(string) : "";
        return switch (SearchSqlValidator.normalizeOperator(comparison_type)) {
            case "IS NULL" -> "NULL";
            case "IS NOT NULL" -> "NOT NULL";
            case "IS" -> literal.equals("NULL") || literal.equals("NOT NULL") ? literal : null;
            case "IS NOT" -> literal.equals("NULL") ? "NOT NULL" : null;
            default -> null;
        };
    }
}
