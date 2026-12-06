package snapshots

trait Named:
  def name: String

class Animal extends Named:
  def name: String = "animal"

class Dog extends Animal:
  override def name: String = "dog"

object Registry extends Named:
  def name: String = "registry"

case class Tag(name: String) extends Named

enum Shape extends Named:
  case Dot
  case Circle(radius: Double)
  def name: String = toString

class Square(side: Double) extends JavaShape:
  def area(): Double = side * side
