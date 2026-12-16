package org.nrg.xnat.customforms.helpers;

import org.nrg.xnat.customforms.pojo.CollatedLegacyCustomVariable;
import org.nrg.xnat.customforms.pojo.LegacyCustomVariable;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;

public class CustomVariableMigrationHelper {

    public CustomVariableMigrationHelper(final JdbcTemplate template) {
        this.template = template;
    }

    /**
     * Reads a field-definition ID from a request as a number.
     *
     * @param value The value from the request.
     *
     * @return The number, or -1, which no row has, if the value is not a whole number.
     */
    public static int numericIdOf(final String value) {
        try {
            return value == null ? -1 : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Runs a query that takes no values.
     *
     * <p>This is what {@link #doQuery(String, Object...)} does when it is given no arguments. It is a method of its
     * own so that code compiled against an earlier release keeps running: a call site compiled against a
     * one-argument signature does not find the varargs method by itself.</p>
     *
     * <p>A value that comes from a request belongs in an argument, not in the query text.</p>
     *
     * @param queryStr The query.
     *
     * @return The rows the query returns.
     */
    public List<LegacyCustomVariable> doQuery(final String queryStr) {
        return doQuery(queryStr, new Object[0]);
    }

    /**
     * Runs a query, binding each argument to a placeholder in it.
     *
     * <p>A value that comes from a request belongs in an argument, not in the query text.</p>
     *
     * @param queryStr  The query, with a placeholder for each value it takes.
     * @param arguments The values to bind.
     *
     * @return The rows the query returns.
     */
    public List<LegacyCustomVariable> doQuery(final String queryStr, final Object... arguments) {
        List<LegacyCustomVariable> legacyCustomVariables =  template.query(queryStr, arguments,
                (rs, rowNum) ->
                        new LegacyCustomVariable(
                                rs.getInt("xnat_fielddefinitiongroup_id"),
                                rs.getString("id"),
                                rs.getString("description"),
                                rs.getString("data_type"),
                                rs.getString("xnat_projectdata_id"),
                                rs.getInt("shareable"),
                                rs.getInt("project_specific")
                        )
        );
        return legacyCustomVariables;
    }

    public List<CollatedLegacyCustomVariable> collate(List<LegacyCustomVariable> legacyCustomVariables) {
        List<CollatedLegacyCustomVariable> collatedLegacyCustomVariables = new ArrayList<CollatedLegacyCustomVariable>();
        Map<Integer, List<String>> fieldDefinitionsAppliesToProjects = legacyCustomVariables.stream().collect(
                groupingBy(LegacyCustomVariable::getFieldDefinitionGroupId,
                        mapping(LegacyCustomVariable::getProjectId, toList())));
        Set<Integer> fieldDefinitionGroupIds = fieldDefinitionsAppliesToProjects.keySet();
        for (Integer id: fieldDefinitionGroupIds) {
            LegacyCustomVariable l  = getByFieldDefinitionGroupId(id, legacyCustomVariables);
            if (l != null) {
                CollatedLegacyCustomVariable collatedLegacyCustomVariable = getBasicInfo(l);
                collatedLegacyCustomVariable.setProjectIds(fieldDefinitionsAppliesToProjects.get(id));
                collatedLegacyCustomVariables.add(collatedLegacyCustomVariable);
            }
        }
        return collatedLegacyCustomVariables;
    }

    @Nullable
    private LegacyCustomVariable getByFieldDefinitionGroupId(int fieldDefinitionGroupId, final List<LegacyCustomVariable> legacyCustomVariables ) {
        if (legacyCustomVariables == null ) {
            return null;
        }
        LegacyCustomVariable found = null;
        for (LegacyCustomVariable l: legacyCustomVariables) {
            if (l.getFieldDefinitionGroupId() == fieldDefinitionGroupId) {
                found = l;
                break;
            }
        }
        return found;
    }

    private CollatedLegacyCustomVariable getBasicInfo(LegacyCustomVariable legacyCustomVariable) {
        CollatedLegacyCustomVariable collatedLegacyCustomVariable = new CollatedLegacyCustomVariable(legacyCustomVariable);
        return  collatedLegacyCustomVariable;
    }




    private final JdbcTemplate template;


}
