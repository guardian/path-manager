package smoke

import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.DumperOptions.FlowStyle
import org.yaml.snakeyaml.nodes.{MappingNode, Node, NodeTuple, ScalarNode, Tag}

import java.io.{Reader, StringWriter}
import scala.jdk.CollectionConverters._

private[smoke] object SliceTemplate {
  private val selection = Vector(
    "Parameters" -> Vector("Stage"),
    "Mappings" -> Vector("StageMap"),
    "Conditions" -> Vector("IsCode", "IsProd"),
    "Resources" -> Vector("PathsTable", "SequenceTable")
  )

  def apply(source: Reader): String = {
    val yaml = new Yaml()
    val root = entries(yaml.compose(source), "template")
    require(!root.contains("Transform"), "Expected a template without a Transform")

    val sections = selection.map { case (name, keys) =>
      val section = root.getOrElse(name, throw new IllegalArgumentException(s"Missing $name"))
      val contents = entries(section.getValueNode, name)
      val selected = keys.map { key =>
        contents.getOrElse(key, throw new IllegalArgumentException(s"Missing $name.$key"))
      }
      new NodeTuple(section.getKeyNode, mapping(selected))
    }

    // Preserve the original nodes, including short-form CloudFormation tags.
    val output = new StringWriter()
    yaml.serialize(mapping(root.get("AWSTemplateFormatVersion").toVector ++ sections), output)
    output.toString
  }

  private def entries(node: Node, location: String): Map[String, NodeTuple] = node match {
    case mapping: MappingNode =>
      val pairs = mapping.getValue.asScala.map { entry =>
        entry.getKeyNode match {
          case key: ScalarNode if key.getTag == Tag.STR => key.getValue -> entry
          case _ => throw new IllegalArgumentException(s"$location: expected string keys")
        }
      }
      require(pairs.map(_._1).distinct.size == pairs.size, s"$location: duplicate keys")
      pairs.toMap
    case _ => throw new IllegalArgumentException(s"$location: expected a mapping")
  }

  private def mapping(nodes: Vector[NodeTuple]): MappingNode =
    new MappingNode(Tag.MAP, nodes.asJava, FlowStyle.BLOCK)
}
