package smoke

import org.scalatest.funsuite.AnyFunSuite
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.nodes.{MappingNode, Node, ScalarNode}

import java.io.{StringReader, StringWriter}
import scala.jdk.CollectionConverters._

class SliceTemplateTest extends AnyFunSuite {
  private val template =
    """AWSTemplateFormatVersion: '2010-09-09'
      |Parameters:
      |  Stage: {Type: String}
      |  AMI: {Type: String}
      |Mappings:
      |  StageMap:
      |    CODE: {PathsTableCapacity: 5}
      |Conditions:
      |  IsCode: !Equals [!Ref Stage, CODE]
      |  IsProd: !Equals [!Ref Stage, PROD]
      |Resources:
      |  PathsTable:
      |    Type: AWS::DynamoDB::Table
      |    Properties:
      |      TableName: !Sub '${Stage}-pathManager-paths'
      |      ProvisionedThroughput:
      |        ReadCapacityUnits: !FindInMap [StageMap, !Ref Stage, PathsTableCapacity]
      |      StreamSpecification: !If [IsCode, {StreamViewType: NEW_AND_OLD_IMAGES}, !Ref 'AWS::NoValue']
      |  SequenceTable:
      |    Type: AWS::DynamoDB::Table
      |    Properties:
      |      Tags:
      |        - !If [IsProd, {Key: devx-backup-enabled, Value: 'true'}, !Ref 'AWS::NoValue']
      |  PathManagerRole:
      |    Type: AWS::IAM::Role
      |""".stripMargin

  private def slice(source: String): String = SliceTemplate(new StringReader(source))

  test("retains both tables and their CloudFormation intrinsics without EC2 or IAM inputs") {
    val yaml = new Yaml()
    val original = entries(yaml.compose(new StringReader(template)))
    val sliced = entries(yaml.compose(new StringReader(slice(template))))
    val expected = Map(
      "Parameters" -> Set("Stage"),
      "Mappings" -> Set("StageMap"),
      "Conditions" -> Set("IsCode", "IsProd"),
      "Resources" -> Set("PathsTable", "SequenceTable")
    )
    def render(node: Node): String = {
      val output = new StringWriter()
      yaml.serialize(node, output)
      output.toString
    }
    val version = "AWSTemplateFormatVersion"
    assert(sliced.keySet == expected.keySet + version)
    assert(render(sliced(version)) == render(original(version)))
    expected.foreach { case (section, keys) =>
      val kept = entries(sliced(section))
      assert(kept.keySet == keys)
      val source = entries(original(section))
      keys.foreach(key => assert(render(kept(key)) == render(source(key))))
    }
  }

  test("fails when the pinned template lacks a table or a required condition") {
    val missingTable = intercept[IllegalArgumentException](
      slice(template.replace("SequenceTable:", "OtherTable:"))
    )
    assert(missingTable.getMessage == "Missing Resources.SequenceTable")
    val missingCondition = intercept[IllegalArgumentException](
      slice(template.replace("IsProd:", "OtherCondition:"))
    )
    assert(missingCondition.getMessage == "Missing Conditions.IsProd")
  }

  private def entries(node: Node): Map[String, Node] =
    node
      .asInstanceOf[MappingNode]
      .getValue
      .asScala
      .map { entry =>
        entry.getKeyNode.asInstanceOf[ScalarNode].getValue -> entry.getValueNode
      }
      .toMap
}
