package org.nrg.xnat.restlet.resources.search;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xft.db.MaterializedView;
import org.nrg.xft.db.MaterializedViewI;
import org.nrg.xft.security.UserI;
import org.restlet.data.MediaType;
import org.restlet.data.Method;
import org.restlet.data.Request;
import org.restlet.data.Response;
import org.restlet.data.Status;
import org.restlet.resource.Variant;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * A cached-search request that fails answers with its status and message and no table: an empty table can't be
 * written out, and writing one turned every such answer into a 500.
 */
public class CachedSearchErrorResponseTest {
    private static final Variant JSON = new Variant(MediaType.APPLICATION_JSON);

    private MockedStatic<MaterializedView> materializedView;
    private MaterializedViewI              view;
    private UserI                          owner;
    private Response                       response;

    @Before
    public void setUp() {
        owner = mock(UserI.class);
        when(owner.getLogin()).thenReturn("owner");
        view = mock(MaterializedViewI.class);
        when(view.getUser_name()).thenReturn("owner");
        materializedView = mockStatic(MaterializedView.class);
        materializedView.when(() -> MaterializedView.retrieveView(anyString(), any(UserI.class))).thenReturn(view);
        response = new Response(new Request());
    }

    @After
    public void tearDown() {
        materializedView.close();
    }

    @Test
    public void aRefusedSortAnswers422WithItsMessage() throws Exception {
        when(view.getData(any(), any(), any())).thenThrow(new InvalidSearchException("The search has no column named no_such_column."));
        final CachedSearchResource resource = searchResource("no_such_column", "DESC");

        assertThat(resource.getRepresentation(JSON)).isNull();
        assertThat(response.getStatus().getCode()).isEqualTo(Status.CLIENT_ERROR_UNPROCESSABLE_ENTITY.getCode());
        assertThat(response.getStatus().getDescription()).isEqualTo("The search has no column named no_such_column.");
    }

    @Test
    public void aSearchWhoseTableIsGoneAnswers410() throws Exception {
        when(view.getData(any(), any(), any())).thenThrow(new SQLException("relation does not exist"));

        assertThat(searchResource(null, null).getRepresentation(JSON)).isNull();
        assertThat(response.getStatus().getCode()).isEqualTo(Status.CLIENT_ERROR_GONE.getCode());
    }

    @Test
    public void aSearchThatHasExpiredAnswers410WithTheMessage() throws Exception {
        // XNAT drops an unused cached search with its record, so the view can't be found at all.
        materializedView.when(() -> MaterializedView.retrieveView(anyString(), any(UserI.class))).thenReturn(null);

        assertThat(searchResource(null, null).getRepresentation(JSON)).isNull();
        assertThat(response.getStatus().getCode()).isEqualTo(Status.CLIENT_ERROR_GONE.getCode());
        assertThat(response.getStatus().getDescription()).isEqualTo(CachedSearchResource.EXPIRED);
    }

    @Test
    public void theColumnsOfASearchThatHasExpiredAnswer410WithTheMessage() throws Exception {
        materializedView.when(() -> MaterializedView.retrieveView(anyString(), any(UserI.class))).thenReturn(null);

        assertThat(columnResource("label").represent(JSON)).isNull();
        assertThat(response.getStatus().getCode()).isEqualTo(Status.CLIENT_ERROR_GONE.getCode());
        assertThat(response.getStatus().getDescription()).isEqualTo(CachedSearchResource.EXPIRED);
    }

    @Test
    public void anyOtherFailureAnswers500WithoutATable() throws Exception {
        when(view.getData(any(), any(), any())).thenThrow(new IllegalStateException("broken"));

        assertThat(searchResource(null, null).getRepresentation(JSON)).isNull();
        assertThat(response.getStatus().getCode()).isEqualTo(Status.SERVER_ERROR_INTERNAL.getCode());
    }

    @Test
    public void anUnknownColumnsValuesAnswer404WithTheMessage() throws Exception {
        when(view.getColumnValues(anyString())).thenThrow(new InvalidSearchException("The search has no column named no_such_column."));

        assertThat(columnResource("no_such_column").represent(JSON)).isNull();
        assertThat(response.getStatus().getCode()).isEqualTo(Status.CLIENT_ERROR_NOT_FOUND.getCode());
        assertThat(response.getStatus().getDescription()).isEqualTo("The search has no column named no_such_column.");
    }

    @Test
    public void theColumnsOfASearchWhoseTableIsGoneAnswer410() throws Exception {
        when(view.getColumnValues(anyString())).thenThrow(new SQLException("relation does not exist"));

        assertThat(columnResource("label").represent(JSON)).isNull();
        assertThat(response.getStatus().getCode()).isEqualTo(Status.CLIENT_ERROR_GONE.getCode());
    }

    /**
     * Makes the resource without running its constructor, which needs a whole request and a logged-in session.
     */
    private CachedSearchResource searchResource(final String sortBy, final String sortOrder) {
        final CachedSearchResource resource = mock(CachedSearchResource.class, withSettings().defaultAnswer(CALLS_REAL_METHODS));
        resource.setRequest(new Request(Method.GET, "http://localhost/data/search/_owner_1?format=json" + (sortBy != null ? "&sortBy=" + sortBy + "&sortOrder=" + sortOrder : "")));
        resource.setResponse(response);
        resource.tableName = "_owner_1";
        resource.sortBy = sortBy;
        resource.sortOrder = sortOrder;
        doReturn(owner).when(resource).getUser();
        doReturn(MediaType.APPLICATION_JSON).when(resource).getRequestedMediaType();
        doReturn(MediaType.APPLICATION_JSON).when(resource).overrideVariant(any());
        return resource;
    }

    private CachedSearchColumnResource columnResource(final String column) {
        final CachedSearchColumnResource resource = mock(CachedSearchColumnResource.class, withSettings().defaultAnswer(CALLS_REAL_METHODS));
        resource.setRequest(new Request(Method.GET, "http://localhost/data/search/_owner_1/" + column + "?format=json"));
        resource.setResponse(response);
        resource.tableName = "_owner_1";
        resource.columnName = column;
        doReturn(owner).when(resource).getUser();
        doReturn(MediaType.APPLICATION_JSON).when(resource).overrideVariant(any());
        return resource;
    }
}
