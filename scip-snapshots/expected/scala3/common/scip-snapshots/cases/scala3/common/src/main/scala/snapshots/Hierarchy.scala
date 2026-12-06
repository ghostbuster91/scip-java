  package snapshots
  
  trait Named:
//      ^^^^^ definition scip-java maven . . snapshots/Named#
//            kind Trait
//            display_name Named
    def name: String
//   definition scip-java maven . . snapshots/Named#`<init>`().
//   kind Constructor
//   display_name <init>
//   signature_documentation
//   > ()scala.Unit
//      ^^^^ definition scip-java maven . . snapshots/Named#name().
//           kind AbstractMethod
//           display_name name
//           signature_documentation
//           > scala.Predef.String
//           relationship scip-java maven . . snapshots/Animal#name(). implementation reference
//           relationship scip-java maven . . snapshots/Dog#name(). implementation reference
//           relationship scip-java maven . . snapshots/Registry.name(). implementation reference
//           relationship scip-java maven . . snapshots/Shape#name(). implementation reference
//           relationship scip-java maven . . snapshots/Tag#name. implementation reference
//            ^^^^^^ reference scip-java maven . . scala/Predef.String#
  
  class Animal extends Named:
//      ^^^^^^ definition scip-java maven . . snapshots/Animal#
//             kind Class
//             display_name Animal
//             signature_documentation
//             > extends snapshots.Named
//             relationship scip-java maven . . snapshots/Named# implementation
//                      definition scip-java maven . . snapshots/Animal#`<init>`().
//                      kind Constructor
//                      display_name <init>
//                      signature_documentation
//                      > ()scala.Unit
//                     ^^^^^ reference scip-java maven . . snapshots/Named#
    def name: String = "animal"
//      ^^^^ definition scip-java maven . . snapshots/Animal#name().
//           kind Method
//           display_name name
//           signature_documentation
//           > scala.Predef.String
//           relationship scip-java maven . . snapshots/Dog#name(). implementation reference
//           relationship scip-java maven . . snapshots/Named#name(). implementation reference
//            ^^^^^^ reference scip-java maven . . scala/Predef.String#
  
  class Dog extends Animal:
//      ^^^ definition scip-java maven . . snapshots/Dog#
//          kind Class
//          display_name Dog
//          signature_documentation
//          > extends snapshots.Animal
//          relationship scip-java maven . . snapshots/Animal# implementation
//          relationship scip-java maven . . snapshots/Named# implementation
//                   definition scip-java maven . . snapshots/Dog#`<init>`().
//                   kind Constructor
//                   display_name <init>
//                   signature_documentation
//                   > ()scala.Unit
//                  ^^^^^^ reference scip-java maven . . snapshots/Animal#`<init>`().
//                  ^^^^^^ reference scip-java maven . . snapshots/Animal#
    override def name: String = "dog"
//               ^^^^ definition scip-java maven . . snapshots/Dog#name().
//                    kind Method
//                    display_name name
//                    signature_documentation
//                    > scala.Predef.String
//                    relationship scip-java maven . . snapshots/Animal#name(). implementation reference
//                    relationship scip-java maven . . snapshots/Named#name(). implementation reference
//                     ^^^^^^ reference scip-java maven . . scala/Predef.String#
  
  object Registry extends Named:
//       ^^^^^^^^ definition scip-java maven . . snapshots/Registry.
//                kind Object
//                display_name Registry
//                signature_documentation
//                > extends snapshots.Named
//                relationship scip-java maven . . snapshots/Named# implementation
//                         definition scip-java maven . . snapshots/Registry.`<init>`().
//                         kind Constructor
//                         display_name <init>
//                         signature_documentation
//                         > ()scala.Unit
//                        ^^^^^ reference scip-java maven . . snapshots/Named#
    def name: String = "registry"
//      ^^^^ definition scip-java maven . . snapshots/Registry.name().
//           kind Method
//           display_name name
//           signature_documentation
//           > scala.Predef.String
//           relationship scip-java maven . . snapshots/Named#name(). implementation reference
//            ^^^^^^ reference scip-java maven . . scala/Predef.String#
  
  case class Tag(name: String) extends Named
// definition scip-java maven . . snapshots/Tag.`<init>`().
// kind Constructor
// display_name <init>
// signature_documentation
// > ()scala.Unit
// relationship scip-java maven . . snapshots/Tag.apply(). reference
//           ^^^ definition scip-java maven . . snapshots/Tag#
//               kind Class
//               display_name Tag
//               signature_documentation
//               > extends snapshots.Named with scala.Product with scala.Serializable
//               relationship scip-java maven . . scala/Equals# implementation
//               relationship scip-java maven . . scala/Product# implementation
//               relationship scip-java maven . . snapshots/Named# implementation
//               relationship scip-java maven . . snapshots/Tag. reference
//               relationship scip-java maven . . snapshots/Tag.apply(). reference
//               relationship scip-java maven jdk 17 java/io/Serializable# implementation
//               definition scip-java maven . . snapshots/Tag#`<init>`().
//               kind Constructor
//               display_name <init>
//               signature_documentation
//               > (name: scala.Predef.String)scala.Unit
//               ^^^^ definition scip-java maven . . snapshots/Tag#`<init>`().(name)
//                    kind Parameter
//                    display_name name
//                    signature_documentation
//                    > scala.Predef.String
//                    relationship scip-java maven . . snapshots/Tag#copy().(name) reference
//                    relationship scip-java maven . . snapshots/Tag#name. reference
//                    relationship scip-java maven . . snapshots/Tag.apply().(name) reference
//               ^^^^ definition scip-java maven . . snapshots/Tag#name.
//                    kind Method
//                    display_name name
//                    signature_documentation
//                    > scala.Predef.String
//                    relationship scip-java maven . . snapshots/Named#name(). implementation reference
//                    relationship scip-java maven . . snapshots/Tag#`<init>`().(name) reference
//                    relationship scip-java maven . . snapshots/Tag#copy().(name) reference
//                    relationship scip-java maven . . snapshots/Tag.apply().(name) reference
//                     ^^^^^^ reference scip-java maven . . scala/Predef.String#
//                                     ^^^^^ reference scip-java maven . . snapshots/Named#
  
  enum Shape extends Named:
//     ^^^^^ definition scip-java maven . . snapshots/Shape#
//           kind Enum
//           display_name Shape
//           signature_documentation
//           > extends snapshots.Named with scala.reflect.Enum
//           relationship scip-java maven . . scala/Equals# implementation
//           relationship scip-java maven . . scala/Product# implementation
//           relationship scip-java maven . . scala/reflect/Enum# implementation
//           relationship scip-java maven . . snapshots/Named# implementation
//           relationship scip-java maven . . snapshots/Shape. reference
//           relationship scip-java maven jdk 17 java/io/Serializable# implementation
//                    definition scip-java maven . . snapshots/Shape#`<init>`().
//                    kind Constructor
//                    display_name <init>
//                    signature_documentation
//                    > ()scala.Unit
//                   ^^^^^ reference scip-java maven . . snapshots/Named#
    case Dot
//   definition scip-java maven . . snapshots/Shape.`<init>`().
//   kind Constructor
//   display_name <init>
//   signature_documentation
//   > ()scala.Unit
//       ^^^ definition scip-java maven . . snapshots/Shape.Dot.
//           kind StaticMethod
//           display_name Dot
//           signature_documentation
//           > snapshots.Shape
    case Circle(radius: Double)
//   definition scip-java maven . . snapshots/Shape.Circle.`<init>`().
//   kind Constructor
//   display_name <init>
//   signature_documentation
//   > ()scala.Unit
//   relationship scip-java maven . . snapshots/Shape.Circle.apply(). reference
//       ^^^^^^ definition scip-java maven . . snapshots/Shape.Circle#
//              kind Enum
//              display_name Circle
//              signature_documentation
//              > extends snapshots.Shape
//              relationship scip-java maven . . scala/Equals# implementation
//              relationship scip-java maven . . scala/Product# implementation
//              relationship scip-java maven . . scala/reflect/Enum# implementation
//              relationship scip-java maven . . snapshots/Named# implementation
//              relationship scip-java maven . . snapshots/Shape# implementation
//              relationship scip-java maven . . snapshots/Shape.Circle. reference
//              relationship scip-java maven . . snapshots/Shape.Circle.apply(). reference
//              relationship scip-java maven jdk 17 java/io/Serializable# implementation
//       ^^^^^^ definition scip-java maven . . snapshots/Shape.Circle.
//              kind Object
//              display_name Circle
//              signature_documentation
//              > Shape$.this.Circle$
//              relationship scip-java maven . . scala/deriving/Mirror# implementation
//              relationship scip-java maven . . scala/deriving/Mirror.Product# implementation
//              relationship scip-java maven . . snapshots/Shape.Circle# reference
//              relationship scip-java maven . . snapshots/Shape.Circle.apply(). reference
//              definition scip-java maven . . snapshots/Shape.Circle#`<init>`().
//              kind Constructor
//              display_name <init>
//              signature_documentation
//              > (radius: scala.Double)scala.Unit
//              ^^^^^^ definition scip-java maven . . snapshots/Shape.Circle#`<init>`().(radius)
//                     kind Parameter
//                     display_name radius
//                     signature_documentation
//                     > scala.Double
//                     relationship scip-java maven . . snapshots/Shape.Circle#copy().(radius) reference
//                     relationship scip-java maven . . snapshots/Shape.Circle#radius. reference
//                     relationship scip-java maven . . snapshots/Shape.Circle.apply().(radius) reference
//              ^^^^^^ definition scip-java maven . . snapshots/Shape.Circle#radius.
//                     kind Method
//                     display_name radius
//                     signature_documentation
//                     > scala.Double
//                     relationship scip-java maven . . snapshots/Shape.Circle#`<init>`().(radius) reference
//                     relationship scip-java maven . . snapshots/Shape.Circle#copy().(radius) reference
//                     relationship scip-java maven . . snapshots/Shape.Circle.apply().(radius) reference
//                      ^^^^^^ reference scip-java maven . . scala/Double#
    def name: String = toString
//      ^^^^ definition scip-java maven . . snapshots/Shape#name().
//           kind Method
//           display_name name
//           signature_documentation
//           > scala.Predef.String
//           relationship scip-java maven . . snapshots/Named#name(). implementation reference
//            ^^^^^^ reference scip-java maven . . scala/Predef.String#
//                     ^^^^^^^^ reference scip-java maven . . scala/Any#toString().
  
  class Square(side: Double) extends JavaShape:
//      ^^^^^^ definition scip-java maven . . snapshots/Square#
//             kind Class
//             display_name Square
//             signature_documentation
//             > extends snapshots.JavaShape
//             relationship scip-java maven . . snapshots/JavaShape# implementation
//             definition scip-java maven . . snapshots/Square#`<init>`().
//             kind Constructor
//             display_name <init>
//             signature_documentation
//             > (side: scala.Double)scala.Unit
//             ^^^^ definition scip-java maven . . snapshots/Square#`<init>`().(side)
//                  kind Parameter
//                  display_name side
//                  signature_documentation
//                  > scala.Double
//                  relationship scip-java maven . . snapshots/Square#side. reference
//             ^^^^ definition scip-java maven . . snapshots/Square#side.
//                  kind Method
//                  display_name side
//                  signature_documentation
//                  > scala.Double
//                  relationship scip-java maven . . snapshots/Square#`<init>`().(side) reference
//                   ^^^^^^ reference scip-java maven . . scala/Double#
//                                   ^^^^^^^^^ reference scip-java maven . . snapshots/JavaShape#
    def area(): Double = side * side
//      ^^^^ definition scip-java maven . . snapshots/Square#area().
//           kind Method
//           display_name area
//           signature_documentation
//           > ()scala.Double
//           relationship scip-java maven . . snapshots/JavaShape#area(). implementation reference
//              ^^^^^^ reference scip-java maven . . scala/Double#
//                       ^^^^ reference scip-java maven . . snapshots/Square#side.
//                            ^ reference scip-java maven . . scala/Double#`*`(+6).
//                              ^^^^ reference scip-java maven . . snapshots/Square#side.
  
