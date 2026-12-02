package kr.ac.jbnu.se.tetris;

/**
 * 테트로미노(블록) 7종과 "블록 없음"을 나타내는 열거형.
 * 선언 순서(ordinal)가 {@link Shape}의 좌표 표 인덱스로 쓰이므로 순서를 바꾸면 안 됩니다.
 * 괄호 안은 {@link GameEngine#symbol}이 보드에 저장하는 문자입니다.
 */
public enum Tetrominoes {
	NoShape,        // 빈칸 / 블록 없음 (' ')
	ZShape,         // Z 블록 ('Z')
	SShape,         // S 블록 ('S')
	LineShape,      // 일자 I 블록 ('I')
	TShape,         // T 블록 ('T')
	SquareShape,    // 정사각형 O 블록 ('O')
	LShape,         // 화면에서 발이 왼쪽을 향함 → 실제로는 J 블록 ('J')
	MirroredLShape  // 화면에서 발이 오른쪽을 향함 → 실제로는 L 블록 ('L')
}
