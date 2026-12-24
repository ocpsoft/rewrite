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
package org.ocpsoft.rewrite.param;

import org.junit.Before;
import org.junit.Test;
import org.ocpsoft.rewrite.mock.MockEvaluationContext;
import org.ocpsoft.rewrite.mock.MockRewrite;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @author <a href="mailto:lincolnbaxter@gmail.com">Lincoln Baxter, III</a>
 * 
 */
public class DefaultParameterValueStoreTest
{
   private MockRewrite event;
   private MockEvaluationContext context;

   @Before
   public void before()
   {
      event = new MockRewrite();
      context = new MockEvaluationContext();
      context.put(ParameterStore.class, new DefaultParameterStore());
      context.put(ParameterValueStore.class, new DefaultParameterValueStore());
   }

   @Test
   public void testCopiesKeepTheirOwnSubmittedValuesInOrder()
   {
      ParameterStore store = DefaultParameterStore.getInstance(context);
      Parameter<?> first = store.get("first", new DefaultParameter("first"));
      Parameter<?> second = store.get("second", new DefaultParameter("second"));
      DefaultParameterValueStore original = new DefaultParameterValueStore();
      DefaultParameterValueStore emptyCopy = new DefaultParameterValueStore(original);

      assertThat(original.submit(event, context, first, "one")).isTrue();
      DefaultParameterValueStore copy = new DefaultParameterValueStore(original);
      assertThat(copy.submit(event, context, second, "two")).isTrue();

      assertThat(emptyCopy.iterator().hasNext()).isFalse();
      assertThat(emptyCopy.retrieve(first)).isNull();
      assertThat(original.retrieve(second)).isNull();
      assertThat(copy.retrieve(first)).isEqualTo("one");
      assertThat(copy.retrieve(second)).isEqualTo("two");
      assertThat(copy).extracting(entry -> entry.getValue()).containsExactly("one", "two");
   }

   @Test
   public void testSubmitSimpleValue()
   {
      ParameterStore store = DefaultParameterStore.getInstance(context);
      ParameterValueStore valueStore = DefaultParameterValueStore.getInstance(context);

      Parameter<?> parameter = store.get("foo", new DefaultParameter("foo"));
      String expected = "value";
      assertThat(valueStore.submit(event, context, parameter, expected)).isTrue();
      assertThat(valueStore.retrieve(parameter)).isEqualTo(expected);
   }

   @Test
   public void testSubmitMultiple()
   {
      ParameterStore store = DefaultParameterStore.getInstance(context);
      ParameterValueStore valueStore = DefaultParameterValueStore.getInstance(context);

      Parameter<?> parameter = store.get("foo", new DefaultParameter("foo"));
      String expected = "value";
      assertThat(valueStore.submit(event, context, parameter, expected)).isTrue();
      assertThat(valueStore.submit(event, context, parameter, expected)).isTrue();
      assertThat(valueStore.retrieve(parameter)).isEqualTo(expected);
   }

   @Test
   public void testSubmitMultipleNotMatching()
   {
      ParameterStore store = DefaultParameterStore.getInstance(context);
      ParameterValueStore valueStore = DefaultParameterValueStore.getInstance(context);

      Parameter<?> parameter = store.get("foo", new DefaultParameter("foo"));
      String expected = "value";
      assertThat(valueStore.submit(event, context, parameter, expected)).isTrue();
      assertThat(valueStore.submit(event, context, parameter, expected + "bad")).isFalse();
      assertThat(valueStore.retrieve(parameter)).isEqualTo(expected);
   }

   @Test
   public void testSubmitSimpleConstrainedValue()
   {
      ParameterStore store = DefaultParameterStore.getInstance(context);
      ParameterValueStore valueStore = DefaultParameterValueStore.getInstance(context);

      Parameter<?> parameter = store.get("foo", new DefaultParameter("foo").constrainedBy(new RegexConstraint("\\w+")));
      String expected = "value";
      assertThat(valueStore.isValid(event, context, parameter, "y7* ^T&")).isFalse();
      assertThat(valueStore.submit(event, context, parameter, expected)).isTrue();
      assertThat(valueStore.retrieve(parameter)).isEqualTo(expected);
   }
}
