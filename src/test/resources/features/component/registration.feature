Feature: Trainee and trainer registration

  @post_trainees
  Scenario: Trainee registration returns generated credentials
    Given a trainee registration with the names "Luz" and "Castro"
    When the trainee submits the registration
    Then the registration returns generated credentials

  @post_trainers
  Scenario: Trainer registration returns generated credentials
    Given a trainer registration for Ana Rojas with specialization "YOGA"
    When the trainer submits the registration
    Then the registration returns generated credentials

  @post_trainees
  Scenario Outline: Trainee registration rejects a blank <namePart> name
    Given a trainee registration with the names "<firstName>" and "<lastName>"
    When the trainee submits the registration
    Then registration is rejected for field "<field>" with code "NotBlank"

    Examples:
      | namePart | firstName | lastName | field     |
      | first    |           | Castro   | firstName |
      | last     | Luz       |          | lastName  |

  @post_trainers
  Scenario: Trainer registration rejects a specialization outside the catalog
    Given a trainer registration for Ana Rojas with specialization "Quantum Training"
    When the trainer submits the registration
    Then registration is rejected for field "specialization" with code "UnsupportedValue"
