/*
 * Copyright 2018 http4s.org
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

package org.http4s.metrics.prometheus

import cats.effect._
import io.prometheus.metrics.expositionformats.OpenMetricsTextFormatWriter
import io.prometheus.metrics.model.registry.PrometheusRegistry
import io.prometheus.metrics.model.snapshots.CounterSnapshot
import io.prometheus.metrics.model.snapshots.Labels
import munit.CatsEffectSuite
import org.http4s.client.dsl.io._
import org.http4s.dsl.io._
import org.http4s.headers.Accept
import org.http4s.implicits._
import org.typelevel.ci._

class PrometheusExportServiceSuite extends CatsEffectSuite {

  test("Returns Prometheus-format") {
    PrometheusExportService.build[IO].use { svc =>
      svc.routes.orNotFound
        .run(GET(uri"/metrics"))
        .flatMap(resp => resp.as[String])
        .flatMap { resp =>
          IO {
            val lines = resp.linesIterator.toList
            // Assortment of lines that should appear in the output as a sanity check
            assert(clue(lines).contains("# TYPE jvm_memory_pool_max_bytes gauge"))
            assert(clue(lines).contains("# HELP jvm_threads_daemon Daemon thread count of a JVM"))
            assert(clue(lines).contains("# HELP process_open_fds Number of open file descriptors."))
            assert(clue(lines).contains("# TYPE process_open_fds gauge"))
          }
        }
    }
  }

  test("Falls back to a text format when protobuf is requested but not on the classpath") {
    val accept = Accept.parse(
      "application/vnd.google.protobuf;proto=io.prometheus.client.MetricFamily;encoding=delimited;q=0.6," +
        "application/openmetrics-text;version=1.0.0;q=0.5,text/plain;version=0.0.4;q=0.3,*/*;q=0.1"
    )

    PrometheusExportService.build[IO].use { svc =>
      svc.routes.orNotFound
        .run(GET(uri"/metrics", accept.toOption.get))
        .map { resp =>
          assertEquals(
            resp.headers.get(ci"Content-Type").map(_.head.value),
            Some(OpenMetricsTextFormatWriter.CONTENT_TYPE),
          )
        }
    }
  }

  private def counter(value: Double): CounterSnapshot =
    CounterSnapshot
      .builder()
      .name("duplicated")
      .dataPoint(
        CounterSnapshot.CounterDataPointSnapshot
          .builder()
          .value(value)
          .labels(Labels.of("label", "value"))
          .build()
      )
      .build()

  private def registryWithDuplicatedSeries: PrometheusRegistry = {
    val registry = new PrometheusRegistry()
    registry.register(() => counter(1.0))
    registry.register(() => counter(2.0))
    registry
  }

  test("Renders deduplicated snapshots passed to `service(scrape)`") {
    val registry = registryWithDuplicatedSeries

    val scrape = IO(MetricSnapshotsDeduplication.deduplicate(registry.scrape())).map {
      case (snapshots, dropped) =>
        assertEquals(dropped, List(("duplicated", Labels.of("label", "value"))))
        snapshots
    }

    PrometheusExportService
      .service[IO](scrape)
      .orNotFound
      .run(GET(uri"/metrics"))
      .flatMap(_.as[String])
      .map { body =>
        val series = body.linesIterator.filter(_.startsWith("duplicated_total{")).toList
        assertEquals(series.length, 1, series)
        assert(series.head.matches("duplicated_total\\{label=\"value\"\\} [12]\\.0"), series)
      }
  }

  test("`deduplicate` returns the snapshots unchanged when there are no duplicates") {
    val registry = new PrometheusRegistry()
    registry.register(() => counter(1.0))
    val snapshots = registry.scrape()

    assert(MetricSnapshotsDeduplication.deduplicate(snapshots)._1 eq snapshots)
  }

}
