package org.ocpsoft.rewrite.faces;

/*
 * Copyright 2011 <a href="mailto:lincolnbaxter@gmail.com">Lincoln Baxter, III</a>
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.faces.FacesException;
import javax.faces.application.Application;
import javax.faces.application.FacesMessage;
import javax.faces.component.UIViewRoot;
import javax.faces.context.ExternalContext;
import javax.faces.context.FacesContext;
import javax.faces.context.ResponseStream;
import javax.faces.context.ResponseWriter;
import javax.faces.event.PhaseEvent;
import javax.faces.event.PhaseId;
import javax.faces.event.PhaseListener;
import javax.faces.lifecycle.Lifecycle;
import javax.faces.render.RenderKit;
import javax.servlet.ServletContext;
import javax.servlet.http.HttpServletRequest;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.ocpsoft.rewrite.config.Operation;
import org.ocpsoft.rewrite.context.EvaluationContext;
import org.ocpsoft.rewrite.context.RewriteState;
import org.ocpsoft.rewrite.event.Flow;
import org.ocpsoft.rewrite.event.Rewrite;
import org.ocpsoft.rewrite.servlet.RewriteLifecycleContext;
import org.ocpsoft.rewrite.servlet.event.BaseRewrite.ServletRewriteFlow;
import org.ocpsoft.rewrite.servlet.http.HttpRewriteLifecycleContext;
import org.ocpsoft.rewrite.servlet.spi.InboundRewriteProducer;
import org.ocpsoft.rewrite.servlet.spi.OutboundRewriteProducer;
import org.ocpsoft.rewrite.servlet.spi.RequestCycleWrapper;
import org.ocpsoft.rewrite.servlet.spi.RewriteLifecycleListener;
import org.ocpsoft.rewrite.faces.config.PhaseOperation;
import org.ocpsoft.rewrite.servlet.http.event.HttpServletRewrite;
import org.ocpsoft.rewrite.servlet.spi.RewriteResultHandler;
import org.ocpsoft.rewrite.spi.RewriteProvider;

/**
 * Unit tests for the deferred-operation processing of {@link RewritePhaseListener}.
 *
 * Verifies that operations enqueued into the request-scoped queue DURING the processing of another
 * deferred operation (as PhaseBinding.submit() does at JSF lifecycle time) are processed instead of
 * terminating the phase listener with a ConcurrentModificationException.
 */
public class RewritePhaseListenerTest
{
   private final List<String> executed = new ArrayList<String>();
   private RewritePhaseListener listener;
   private FacesContext facesContext;
   private Lifecycle lifecycle;
   private HttpServletRewrite testEvent;
   private EvaluationContext testContext;

   @Before
   public void setup()
   {
      listener = new RewritePhaseListener();

      final Map<String, Object> attributes = new HashMap<String, Object>();
      attributes.put(RewriteLifecycleContext.LIFECYCLE_CONTEXT_KEY, new StubRewriteLifecycleContext());

      HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(
               getClass().getClassLoader(), new Class<?>[] { HttpServletRequest.class }, new InvocationHandler() {
                  @Override
                  public Object invoke(Object proxy, Method method, Object[] args)
                  {
                     switch (method.getName())
                     {
                        case "getAttribute":
                           return attributes.get(args[0]);
                        case "setAttribute":
                           attributes.put((String) args[0], args[1]);
                           return null;
                        case "toString":
                           return "StubRequest";
                        default:
                           throw new UnsupportedOperationException(method.getName());
                     }
                  }
               });

      facesContext = new StubFacesContext(new StubExternalContext(request));
      lifecycle = new StubLifecycle();
      testEvent = new StubHttpServletRewrite(request);
      testContext = new StubEvaluationContext();
   }

   @Test
   public void shouldProcessOperationsEnqueuedDuringAfterPhaseExecution()
   {
      RecordingOperation deferred = new RecordingOperation(executed, "deferred", PhaseId.RESTORE_VIEW, false, null);
      RecordingOperation reEnqueuing = new RecordingOperation(executed, "reEnqueuer", PhaseId.RESTORE_VIEW, false,
               deferred);
      RecordingOperation initial = new RecordingOperation(executed, "initial", PhaseId.RESTORE_VIEW, false, null);

      enqueueAfter(initial, PhaseId.RESTORE_VIEW);
      enqueueAfter(reEnqueuing, PhaseId.RESTORE_VIEW);

      listener.afterPhase(new PhaseEvent(facesContext, PhaseId.RESTORE_VIEW, lifecycle));

      Assert.assertEquals(Arrays.asList("initial", "reEnqueuer", "deferred"), executed);
   }

   @Test
   public void shouldProcessOperationsEnqueuedDuringBeforePhaseExecution()
   {
      RecordingOperation deferred = new RecordingOperation(executed, "deferred", PhaseId.INVOKE_APPLICATION, true,
               null);
      RecordingOperation reEnqueuing = new RecordingOperation(executed, "reEnqueuer", PhaseId.INVOKE_APPLICATION, true,
               deferred);
      RecordingOperation initial = new RecordingOperation(executed, "initial", PhaseId.INVOKE_APPLICATION, true, null);

      enqueueBefore(initial, PhaseId.INVOKE_APPLICATION);
      enqueueBefore(reEnqueuing, PhaseId.INVOKE_APPLICATION);

      listener.beforePhase(new PhaseEvent(facesContext, PhaseId.INVOKE_APPLICATION, lifecycle));

      Assert.assertEquals(Arrays.asList("initial", "reEnqueuer", "deferred"), executed);
   }

   @Test
   public void shouldIgnoreEmptyOperationQueue()
   {
      listener.afterPhase(new PhaseEvent(facesContext, PhaseId.RESTORE_VIEW, lifecycle));
   }

   private void enqueueAfter(final RecordingOperation operation, final PhaseId phase)
   {
      PhaseOperation.enqueue(operation, 0).after(phase).perform(testEvent, testContext);
   }

   private void enqueueBefore(final RecordingOperation operation, final PhaseId phase)
   {
      PhaseOperation.enqueue(operation, 0).before(phase).perform(testEvent, testContext);
   }

   private static final class RecordingOperation implements Operation
   {
      private final List<String> executed;
      private final String name;
      private final PhaseId targetPhase;
      private final boolean beforePhase;
      private final RecordingOperation enqueuedDuringExecution;

      public RecordingOperation(final List<String> executed, final String name,
               final PhaseId targetPhase, final boolean beforePhase,
               final RecordingOperation enqueuedDuringExecution)
      {
         this.executed = executed;
         this.name = name;
         this.targetPhase = targetPhase;
         this.beforePhase = beforePhase;
         this.enqueuedDuringExecution = enqueuedDuringExecution;
      }

      @Override
      public void perform(Rewrite event, EvaluationContext context)
      {
         executed.add(name);
         if (enqueuedDuringExecution != null)
         {
            PhaseOperation<?> deferred = PhaseOperation.enqueue(enqueuedDuringExecution, 1);
            if (beforePhase)
               deferred.before(targetPhase);
            else
               deferred.after(targetPhase);
            deferred.perform(event, context);
         }
      }

      @Override
      public String toString()
      {
         return name;
      }
   }

   private static final class StubRewriteLifecycleContext implements HttpRewriteLifecycleContext
   {
      @Override
      public List<RewriteResultHandler> getResultHandlers()
      {
         return Collections.emptyList();
      }

      @Override
      public List<RewriteLifecycleListener<Rewrite>> getRewriteLifecycleListeners()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public List<RequestCycleWrapper<javax.servlet.ServletRequest, javax.servlet.ServletResponse>> getRequestCycleWrappers()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public List<RewriteProvider<ServletContext, Rewrite>> getRewriteProviders()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public List<InboundRewriteProducer<javax.servlet.ServletRequest, javax.servlet.ServletResponse>> getInboundRewriteEventProducers()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public List<OutboundRewriteProducer<javax.servlet.ServletRequest, javax.servlet.ServletResponse, Object>> getOutboundProducers()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void clear()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Object get(Object name)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void put(Object name, Object value)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public boolean containsKey(Object name)
      {
         throw new UnsupportedOperationException();
      }
   }

   private static final class StubEvaluationContext implements EvaluationContext
   {
      private final Map<Object, Object> map = new HashMap<Object, Object>();

      @Override
      public RewriteState getState()
      {
         return null;
      }

      @Override
      public void addPreOperation(Operation operation)
      {
      }

      @Override
      public void addPostOperation(Operation operation)
      {
      }

      @Override
      public void clear()
      {
         map.clear();
      }

      @Override
      public Object get(Object name)
      {
         return map.get(name);
      }

      @Override
      public void put(Object name, Object value)
      {
         map.put(name, value);
      }

      @Override
      public boolean containsKey(Object name)
      {
         return map.containsKey(name);
      }
   }

   private static final class StubHttpServletRewrite extends
            org.ocpsoft.rewrite.servlet.event.BaseRewrite<HttpServletRequest, javax.servlet.http.HttpServletResponse>
            implements org.ocpsoft.rewrite.servlet.http.event.HttpServletRewrite
   {
      public StubHttpServletRewrite(HttpServletRequest request)
      {
         super(request, null, null);
         setFlow(ServletRewriteFlow.CONTINUE);
      }

      @Override
      public void setFlow(Flow flow)
      {
         super.setFlow((ServletRewriteFlow) flow);
      }

      @Override
      public String getContextPath()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public org.ocpsoft.urlbuilder.Address getInboundAddress()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public org.ocpsoft.urlbuilder.Address getAddress()
      {
         throw new UnsupportedOperationException();
      }
   }

   private static final class StubFacesContext extends FacesContext
   {
      private final ExternalContext externalContext;

      public StubFacesContext(ExternalContext externalContext)
      {
         this.externalContext = externalContext;
      }

      @Override
      public ExternalContext getExternalContext()
      {
         return externalContext;
      }

      @Override
      public Application getApplication()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Iterator<String> getClientIdsWithMessages()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public FacesMessage.Severity getMaximumSeverity()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Iterator<FacesMessage> getMessages()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Iterator<FacesMessage> getMessages(String clientId)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public RenderKit getRenderKit()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public boolean getRenderResponse()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public boolean getResponseComplete()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public ResponseStream getResponseStream()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void setResponseStream(ResponseStream responseStream)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public ResponseWriter getResponseWriter()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void setResponseWriter(ResponseWriter responseWriter)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public UIViewRoot getViewRoot()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void setViewRoot(UIViewRoot viewRoot)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void addMessage(String clientId, FacesMessage message)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void release()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void renderResponse()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void responseComplete()
      {
         throw new UnsupportedOperationException();
      }
   }

   private static final class StubExternalContext extends ExternalContext
   {
      private final Object request;

      public StubExternalContext(Object request)
      {
         this.request = request;
      }

      @Override
      public Object getRequest()
      {
         return request;
      }

      @Override
      public void dispatch(String path) throws IOException
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String encodeActionURL(String url)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String encodeNamespace(String aValue)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String encodeResourceURL(String url)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, Object> getApplicationMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String getAuthType()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Object getContext()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String getInitParameter(String name)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, String> getInitParameterMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String getRemoteUser()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String getRequestContextPath()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, Object> getRequestCookieMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, String> getRequestHeaderMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, String[]> getRequestHeaderValuesMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Locale getRequestLocale()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Iterator<Locale> getRequestLocales()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, Object> getRequestMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, String> getRequestParameterMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Iterator<String> getRequestParameterNames()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, String[]> getRequestParameterValuesMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String getRequestPathInfo()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String getRequestServletPath()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public URL getResource(String path) throws java.net.MalformedURLException
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public InputStream getResourceAsStream(String path)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Set<String> getResourcePaths(String path)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public String encodeWebsocketURL(String url)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Object getResponse()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Object getSession(boolean create)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Map<String, Object> getSessionMap()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public Principal getUserPrincipal()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public boolean isUserInRole(String role)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void log(String message)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void log(String message, Throwable throwable)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void redirect(String url) throws IOException
      {
         throw new UnsupportedOperationException();
      }
   }

   private static final class StubLifecycle extends Lifecycle
   {
      @Override
      public void addPhaseListener(PhaseListener listener)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void execute(FacesContext context) throws FacesException
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public PhaseListener[] getPhaseListeners()
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void removePhaseListener(PhaseListener listener)
      {
         throw new UnsupportedOperationException();
      }

      @Override
      public void render(FacesContext context) throws FacesException
      {
         throw new UnsupportedOperationException();
      }
   }
}
