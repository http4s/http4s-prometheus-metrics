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

import io.prometheus.metrics.model.snapshots.CounterSnapshot
import io.prometheus.metrics.model.snapshots.DataPointSnapshot
import io.prometheus.metrics.model.snapshots.GaugeSnapshot
import io.prometheus.metrics.model.snapshots.HistogramSnapshot
import io.prometheus.metrics.model.snapshots.InfoSnapshot
import io.prometheus.metrics.model.snapshots.Labels
import io.prometheus.metrics.model.snapshots.MetricSnapshot
import io.prometheus.metrics.model.snapshots.MetricSnapshots
import io.prometheus.metrics.model.snapshots.StateSetSnapshot
import io.prometheus.metrics.model.snapshots.SummarySnapshot
import io.prometheus.metrics.model.snapshots.UnknownSnapshot

import scala.collection.mutable
import scala.jdk.CollectionConverters._

object MetricSnapshotsDeduplication {

  /** Keeps the first data point of each series (metric name and label set) and drops the rest.
    *
    * The exposition writers merge the metric families of every collector with the same name, and
    * throw when two data points have the same labels. A single collector that exposes a series
    * another collector already exposes then fails the whole scrape. Use this with
    * `PrometheusExportService.service(scrape)` to render the rest of the metrics.
    *
    * @return
    *   the snapshots without duplicates, and the name and labels of each dropped data point. The
    *   snapshots are returned unchanged when there are no duplicates.
    */
  def deduplicate(snapshots: MetricSnapshots): (MetricSnapshots, List[(String, Labels)]) = {
    val seen = mutable.HashSet.empty[(String, Labels)]
    val dropped = List.newBuilder[(String, Labels)]

    snapshots.asScala.foreach { snapshot =>
      val name = snapshot.getMetadata.getPrometheusName

      snapshot.getDataPoints.asScala.foreach { dataPoint =>
        if (!seen.add((name, dataPoint.getLabels))) dropped += ((name, dataPoint.getLabels))
      }
    }

    dropped.result() match {
      case Nil => (snapshots, Nil)
      case duplicates =>
        val kept = mutable.HashSet.empty[(String, Labels)]

        def keep[A <: DataPointSnapshot](
            name: String,
            dataPoints: java.util.List[A],
        ): java.util.List[A] =
          dataPoints.asScala.filter(dataPoint => kept.add((name, dataPoint.getLabels))).asJava

        val deduplicated = snapshots.asScala.toList.map[MetricSnapshot] { snapshot =>
          val name = snapshot.getMetadata.getPrometheusName

          snapshot match {
            case s: CounterSnapshot =>
              new CounterSnapshot(s.getMetadata, keep(name, s.getDataPoints))
            case s: GaugeSnapshot =>
              new GaugeSnapshot(s.getMetadata, keep(name, s.getDataPoints))
            case s: HistogramSnapshot =>
              new HistogramSnapshot(s.isGaugeHistogram, s.getMetadata, keep(name, s.getDataPoints))
            case s: SummarySnapshot =>
              new SummarySnapshot(s.getMetadata, keep(name, s.getDataPoints))
            case s: InfoSnapshot =>
              new InfoSnapshot(s.getMetadata, keep(name, s.getDataPoints))
            case s: StateSetSnapshot =>
              new StateSetSnapshot(s.getMetadata, keep(name, s.getDataPoints))
            case s: UnknownSnapshot =>
              new UnknownSnapshot(s.getMetadata, keep(name, s.getDataPoints))
            case other =>
              other
          }
        }

        (new MetricSnapshots(deduplicated.asJava), duplicates)
    }
  }

}
