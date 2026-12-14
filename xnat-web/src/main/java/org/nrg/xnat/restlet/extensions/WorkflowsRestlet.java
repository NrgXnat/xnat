/*
 * web: org.nrg.xnat.restlet.extensions.WorkflowsRestlet
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.extensions;

import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.om.WrkWorkflowdata;
import org.nrg.xdat.om.XnatExperimentdata;
import org.nrg.xdat.turbine.utils.PopulateItem;
import org.nrg.xft.XFTItem;
import org.nrg.xft.XFTTable;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.event.persist.PersistentWorkflowUtils;
import org.nrg.xft.exception.DBPoolException;
import org.nrg.xft.search.CriteriaCollection;
import org.nrg.xft.search.SQLClause;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.restlet.XnatRestlet;
import org.nrg.xnat.restlet.resources.SecureResource;
import org.restlet.Context;
import org.restlet.data.MediaType;
import org.restlet.data.Request;
import org.restlet.data.Response;
import org.restlet.data.Status;
import org.restlet.resource.Representation;
import org.restlet.resource.Variant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@XnatRestlet({"/services/workflows","/services/workflows/{PIPELINE_NAME}","/services/workflows/workflowid/{WORKFLOW_PRIMARY_KEY}"})
public class WorkflowsRestlet extends SecureResource {
    private static final Logger _log = LoggerFactory.getLogger(WorkflowsRestlet.class);

	String pipeline_name = null;
	String workflow_primary_key=null;
	String project_id = null;
	String xnat_id = null;
	String status = null;
	final static String DISPLAY_LATEST = "LATEST";
	String display = DISPLAY_LATEST;
	Map<String,Object> form_params = null;
	String[] pipelineList = null;
	String latest_by_param = null;
	public WorkflowsRestlet(Context context, Request request, Response response) {
        super(context, request, response);
		pipeline_name= (String)getParameter(request,"PIPELINE_NAME");
		workflow_primary_key = (String)getParameter(request,"WORKFLOW_PRIMARY_KEY");
		project_id = this.getQueryVariable("project");
		status = this.getQueryVariable("status");
		display = this.getQueryVariable("display");
		form_params = this.getQueryVariablesAsMap();
		xnat_id = this.getQueryVariable("experiment");
		latest_by_param = this.getQueryVariable("latest_by_param");

		if (StringUtils.isNotBlank(pipeline_name))
			pipelineList = pipeline_name.split(",");
		if (StringUtils.isBlank(display)) {
			display = DISPLAY_LATEST;
        }
		if (StringUtils.isNotBlank(workflow_primary_key)) {
			this.getVariants().add(new Variant(MediaType.APPLICATION_ALL_XML));			
		}else {
			this.getVariants().add(new Variant(MediaType.APPLICATION_EXCEL));
		}
		if (_log.isInfoEnabled()) {
            _log.info(getWorkflowParameters());
        }
	}

	@Override
	public Representation represent(Variant variant) {
		MediaType mt = overrideVariant(variant);
		final UserI user = getUser();
		if (workflow_primary_key != null) {
			final PersistentWorkflowI wrkFlow;
			try {
				wrkFlow = PersistentWorkflowUtils.getWorkflowByEventId(user, Integer.parseInt(workflow_primary_key));
			} catch (NumberFormatException e) {
				getResponse().setStatus(Status.CLIENT_ERROR_NOT_FOUND, "Unable to find the workflow entry.");
				return null;
			}
			if (wrkFlow == null) {
				getResponse().setStatus(Status.CLIENT_ERROR_NOT_FOUND, "Unable to find the workflow entry.");
				return null;
			}
			return representItem(((WrkWorkflowdata)wrkFlow).getItem(),mt);
		}else {
			// Every query below filters on the pipeline name and is not valid SQL without one.
			if (pipelineList == null || pipelineList.length == 0) {
				getResponse().setStatus(Status.CLIENT_ERROR_NOT_FOUND, "Unable to find workflow entry with pipeline_name " + pipeline_name);
				return null;
			}

			XnatExperimentdata expt = null;
			if(xnat_id != null){
				expt=XnatExperimentdata.getXnatExperimentdatasById(xnat_id, user, false);
				if(project_id!=null){
					if(expt==null){
						expt = XnatExperimentdata.GetExptByProjectIdentifier(project_id, xnat_id, user, false);
					}
				}
			}
	
			if(expt!=null){
			   try {
				   if (hasWorkFlowParamsFilter()) {
					   final Query query = new Query();
					   query.append("select s.label,e.label,w.id,w.externalid,w.pipeline_name, w.launch_time,w.jobid,w.status,w.current_step_launch_time, w.current_step_id from wrk_workflowdata w ");
					   query.append(" LEFT JOIN xnat_experimentdata e ON e.id=w.id");
					   query.append(" LEFT JOIN xnat_subjectassessordata sa ON sa.id=e.id");
					   query.append(" LEFT JOIN xnat_subjectdata s ON sa.subject_id=s.id");
					   query.append(" LEFT JOIN wrk_abstractexecutionenvironment wa ON wa.wrk_abstractexecutionenvironment_id = w.executionenvironment_wrk_abstractexecutionenvironment_id ");
					   query.append(" LEFT JOIN wrk_xnatexecutionenvironment x ON wa.wrk_abstractexecutionenvironment_id = x.wrk_abstractexecutionenvironment_id");
					   query.append(" LEFT JOIN wrk_xnatexecutionenvironment_parameter xp ON xp.parameters_parameter_wrk_xnatex_wrk_abstractexecutionenvironmen = x.wrk_abstractexecutionenvironment_id");
					   query.append(" where w.id=").bind(expt.getId());
					   query.append(" and ");
					   addPipelineFilter(query, "w");
					   if (status != null) {
						   query.append(" and status = ").bind(status);
					   }
					   addWorkflowParamsConstraints(query);
					   query.append(" ORDER BY e.label, launch_time DESC ");
					   if (display.equalsIgnoreCase(DISPLAY_LATEST)) {
						   query.append(" LIMIT 1 ");
					   }
					   _log.debug(query.toString());
				       
				       
					   mt = overrideVariant(variant);
				       
					   XFTTable table=query.execute();
					   if (table.size()==1 && table.hasMoreRows()) {
						   ArrayList<Hashtable> tableToList = table.toArrayListOfHashtables();
                           @SuppressWarnings("unchecked")
                           Hashtable<String, Object> rowHash = tableToList.getFirst();
						   PopulateItem populator = PopulateItem.Populate(rowHash, user, "wrk:workflowdata", true);
						   return representItem(populator.getItem(), mt);
					   }else {
						   Hashtable<String, Object> params = new Hashtable<>();
						   return representTable(table, mt, params);
					   }
				   }else {
					   org.nrg.xft.search.CriteriaCollection cc = new CriteriaCollection("AND");
					    cc.addClause("wrk:workflowData.ID",expt.getId());
				        if (status != null)
				          cc.addClause("wrk:workflowData.status",status);	
				        //cc.addClause("wrk:workflowData.ExternalID",expt.getProject());
				        cc.addClause("wrk:workflowData.pipeline_name","LIKE","%"+pipeline_name.toLowerCase()+"%");
				        if (display.equalsIgnoreCase(DISPLAY_LATEST)) {
			            	org.nrg.xft.collections.ItemCollection items = org.nrg.xft.search.ItemSearch.GetItems(cc, user, false);
				            ArrayList workitems = items.getItems("wrk:workflowData.launch_time","DESC");
			            	XFTItem latestWrkFlow = (XFTItem)workitems.getFirst();
						    return representItem(latestWrkFlow.getItem(), mt);
			            }else {
					        org.nrg.xft.search.ItemSearch itemSearch = new org.nrg.xft.search.ItemSearch(user, "wrk:workflowdata", cc);
			            	XFTTable table = itemSearch.executeToTable(false);
			        		Hashtable<String,Object> params= new Hashtable<>();
			            	params.put("title", "All workflows");
			            	return representTable(table, mt, params);
			            }
				   }
		       }catch(Exception e) {
                   final String message = "Unable to find workflow entry for pipeline " + pipeline_name + " and experiment." + expt.getId();
                   _log.error(message, e);
                   getResponse().setStatus(Status.CLIENT_ERROR_NOT_FOUND, message);
					return null;
			   }
			}else {
				   final Query query = new Query();
				   query.append("select s.label,e.label,w.id,w.externalid,w.pipeline_name, w.launch_time,w.jobid,w.status,w.current_step_launch_time, w.current_step_id ");
				   boolean hasWorkFlowParamsFilter = hasWorkFlowParamsFilter();
				   boolean hasParamColumns = hasParamColumns();
				   if (hasWorkFlowParamsFilter) {
					   query.append(", xp.name, xp.parameter ");
					   query.append(" from wrk_workflowdata w ");
					   query.append(" LEFT JOIN xnat_experimentdata e ON e.id=w.id");
					   query.append(" LEFT JOIN xnat_subjectassessordata sa ON sa.id=e.id");
					   query.append(" LEFT JOIN xnat_subjectdata s ON sa.subject_id=s.id");
					   query.append(" LEFT JOIN wrk_abstractexecutionenvironment wa ON wa.wrk_abstractexecutionenvironment_id = w.executionenvironment_wrk_abstractexecutionenvironment_id ");
					   query.append(" LEFT JOIN wrk_xnatexecutionenvironment x ON wa.wrk_abstractexecutionenvironment_id = x.wrk_abstractexecutionenvironment_id");
					   query.append(" LEFT JOIN wrk_xnatexecutionenvironment_parameter xp ON xp.parameters_parameter_wrk_xnatex_wrk_abstractexecutionenvironmen = x.wrk_abstractexecutionenvironment_id");
					   query.append(" where ");
					   addPipelineFilter(query, "w");
					   if (status != null)
					      query.append(" and status = ").bind(status);
					   addWorkflowParamsConstraints(query);
				   }else if (hasParamColumns) {
					   String columns = (String)form_params.get("columns");
					   String[] columnlist = null;
					   if (columns != null) columnlist = columns.split(",");
					   String latest_by_param_index = "";
					   if (columnlist != null) {
						   for (int i=0; i<columnlist.length; i++) {
							   // A column name is used as a column alias, which can't be bound, so it has to be a plain
							   // identifier. It is also matched against parameter names, and that value is bound.
							   if (!isColumnName(columnlist[i].trim())) {
								   getResponse().setStatus(Status.CLIENT_ERROR_BAD_REQUEST, "The columns parameter takes a comma-separated list of names made of letters, digits and underscores.");
								   return null;
							   }
							   query.append(", xp"+i+".parameter as " + columnlist[i].trim());
							   if (latest_by_param != null && latest_by_param.equals(columnlist[i])) {
								   latest_by_param_index = ""+i;
							   }
						   }
					   }
					   query.append(" from wrk_workflowdata w ");
					   query.append(" LEFT JOIN xnat_experimentdata e ON e.id=w.id");
					   query.append(" LEFT JOIN xnat_subjectassessordata sa ON sa.id=e.id");
					   query.append(" LEFT JOIN xnat_subjectdata s ON sa.subject_id=s.id");
					   query.append(" LEFT JOIN wrk_abstractexecutionenvironment wa ON wa.wrk_abstractexecutionenvironment_id = w.executionenvironment_wrk_abstractexecutionenvironment_id ");
					   query.append(" LEFT JOIN wrk_xnatexecutionenvironment x ON wa.wrk_abstractexecutionenvironment_id = x.wrk_abstractexecutionenvironment_id");
					   if (columnlist != null) {
						   for (int i=0; i<columnlist.length; i++) {
							   query.append(" LEFT JOIN wrk_xnatexecutionenvironment_parameter xp"+i+" ON xp"+i+".parameters_parameter_wrk_xnatex_wrk_abstractexecutionenvironmen = x.wrk_abstractexecutionenvironment_id");
						   }
					   }
					   query.append(" where ");
					   addPipelineFilter(query, "w");
					   if (status != null)
					      query.append(" and status = ").bind(status);
					   if (columnlist != null) {
						   for (int i=0; i<columnlist.length; i++) {
							   query.append(" and xp"+i+".name=").bind(columnlist[i].trim());
						   }
					   }
					   if (latest_by_param != null) {
						   query.append(" and launch_time = ( ");
						   query.append("select max(launch_time) from wrk_workflowdata w1 ");
						   query.append(" LEFT JOIN wrk_abstractexecutionenvironment wa1 ON wa1.wrk_abstractexecutionenvironment_id = w1.executionenvironment_wrk_abstractexecutionenvironment_id");
						   query.append(" LEFT JOIN wrk_xnatexecutionenvironment x1 ON wa1.wrk_abstractexecutionenvironment_id = x1.wrk_abstractexecutionenvironment_id");
						   query.append(" LEFT JOIN wrk_xnatexecutionenvironment_parameter xp100 ON xp100.parameters_parameter_wrk_xnatex_wrk_abstractexecutionenvironmen = x1.wrk_abstractexecutionenvironment_id");
						   query.append(" where w.id=w1.id and ");
						   addPipelineFilter(query, "w1");
						   query.append(" and xp100.name=xp"+ latest_by_param_index +".name and xp100.parameter=xp" + latest_by_param_index + ".parameter group by w1.id, xp100.name, xp100.parameter");
						   query.append(" ) ");
					   }else if (display.equals(DISPLAY_LATEST)) {
						   query.append(" and launch_time = ( ");
						   query.append("select max(launch_time) from wrk_workflowdata w1 ");
						   query.append(" where w.id=w1.id and ");
						   addPipelineFilter(query, "w1");
						   query.append(" group by w1.id");
						   query.append(" ) ");
					   }
				   }else  {
					   query.append(" from wrk_workflowdata w ");
					   query.append(" LEFT JOIN xnat_experimentdata e ON e.id=w.id");
					   query.append(" LEFT JOIN xnat_subjectassessordata sa ON sa.id=e.id");
					   query.append(" LEFT JOIN xnat_subjectdata s ON sa.subject_id=s.id");
					   query.append(" where ");
					   addPipelineFilter(query, "w");
					   query.append(" and launch_time = ( ");
					   query.append("select max(launch_time) from wrk_workflowdata w1 ");
					   query.append(" where w.id=w1.id and ");
					   addPipelineFilter(query, "w1");
					   query.append("  group by w1.id");
					   query.append(" ) ");
	
					   if (status != null)
					      query.append(" and status = ").bind(status);
				   }
				   if (project_id!=null) {
					   query.append(" and externalid = ").bind(project_id);
				   }
				   query.append(" ORDER BY w.id, launch_time DESC ");

				   _log.debug(query.toString());
			       
			       
				   mt = overrideVariant(variant);
		        try {
					XFTTable table=query.execute();
	        		Hashtable<String,Object> params= new Hashtable<>();
	            	params.put("title", "All " + status + " workflows");
	            	return representTable(table, mt, params);
		        }catch(Exception e) {
					   logger.error(e);
						this.getResponse().setStatus(Status.CLIENT_ERROR_NOT_FOUND,
						"Unable to find workflow entry with pipeline_name " + pipeline_name);
						return null;
		        }
			}
	  }
	}

	/**
	 * SQL text and the values bound into it. Every value that comes from the request goes in through
	 * {@link #bind(String)}, so none of it is ever part of the SQL text.
	 */
	static final class Query {
		private final StringBuilder              sql    = new StringBuilder();
		private final List<SQLClause.ParamValue> values = new ArrayList<>();

		Query append(final String text) {
			sql.append(text);
			return this;
		}

		Query bind(final String value) {
			sql.append("?");
			values.add(new SQLClause.ParamValue(value, Types.VARCHAR));
			return this;
		}

		XFTTable execute() throws SQLException, DBPoolException {
			return XFTTable.ExecutePS(sql.toString(), values.toArray(new SQLClause.ParamValue[0]));
		}

		List<SQLClause.ParamValue> getValues() {
			return values;
		}

		@Override
		public String toString() {
			return sql.toString();
		}
	}

	private static final Pattern COLUMN_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,62}");

	/**
	 * Tests whether a name from the <b>columns</b> parameter can be used as a column alias: a letter or underscore
	 * followed by letters, digits and underscores, no longer than PostgreSQL allows.
	 */
	static boolean isColumnName(final String name) {
		return name != null && COLUMN_NAME.matcher(name).matches();
	}


	@Override
	public boolean allowPost() {
		return false;
	}
	
	@Override
	public boolean allowPut() {
		return false;
	}

	@Override
	public boolean allowDelete() {
		return false;
	}

    private String getWorkflowParameters() {
        return "WorkflowRestlet invoked with parameters:\r" +
                formatParameter("Pipeline name", pipeline_name) +
                formatParameter("Project ID", project_id) +
                formatParameter("Experiment ID", xnat_id) +
                formatParameter("Workflow ID", workflow_primary_key) +
                formatParameter("Status", status) +
                formatParameter("Display", display) +
                formatParameter("Latest by param", latest_by_param) +
                formatParameter("Form parameters", form_params);
		}

    private String formatParameter(final String name, final Object value) {
        final String formattedName = StringUtils.rightPad(name, 20);
		if (value instanceof String string && StringUtils.isNotBlank(string)) {
            return " * %s: %s\r".formatted(formattedName, value);
        } else if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            final Map<String, Object> map = (Map<String, Object>) value;
            final StringBuilder buffer = new StringBuilder(" * ").append(formattedName).append(":\r");
            for (final String key : map.keySet()) {
                buffer.append("    - ").append("%s: %s\r".formatted(StringUtils.rightPad(key, 20), map.get(key).toString())).append("\r");
            }
            return buffer.toString();
        }
        return "";
	}

	private void addWorkflowParamsConstraints(final Query query) {
		query.append(" ");
		if (form_params.size()>0) {
		for(String s:form_params.keySet()){
			if (s.startsWith("param_")) {
				String wrkflow_paramName = s.substring(6);
				String wrkflow_paramValue = (String)form_params.get(s);
				query.append(" and xp.name=").bind(wrkflow_paramName).append(" ");
				if (wrkflow_paramValue != null)
					query.append(" and xp.parameter=").bind(wrkflow_paramValue).append(" ");
			}
		}
		}
	}

	
	private boolean hasWorkFlowParamsFilter() {
		boolean has = false;
		if (form_params.size()>0) {
			for(String s:form_params.keySet()){
				if (s.startsWith("param_")) {
					has = true;
					break;
				}
			}
			}
		  
		return has;
	}

	private boolean hasParamColumns() {
		boolean has = false;
		if (form_params.size()>0) {
			if (form_params.get("columns")!=null) {
				has = true;
			}
		}
		return has;
	}

	private void addPipelineFilter(final Query query, final String prefix) {
		if (pipelineList != null && pipelineList.length > 0) {
			   query.append(" (");
			   for (int i=0; i< pipelineList.length; i++) {
			     query.append(" " + prefix + ".pipeline_name like ").bind("%"+ pipelineList[i]+"%").append(" ");
			   if (pipelineList.length > 1 && i < (pipelineList.length -1)) query.append(" or ");
		     }
			   query.append(" ) ");
		   }
	}
	
}
